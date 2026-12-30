package com.mincheol.metrobusalarm;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.mincheol.metrobusalarm.core.AlarmGate;
import com.mincheol.metrobusalarm.core.AlarmLogic;
import com.mincheol.metrobusalarm.core.AlarmState;
import com.mincheol.metrobusalarm.core.ArrivalAutoStopController;
import com.mincheol.metrobusalarm.core.AudioAlertPlayer;
import com.mincheol.metrobusalarm.core.EtaCalculator;
import com.mincheol.metrobusalarm.core.PositionResolver;
import com.mincheol.metrobusalarm.core.RouteAutoMatcher;
import com.mincheol.metrobusalarm.core.StatusFormatter;
import com.mincheol.metrobusalarm.data.AppPrefs;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.RoutePlan;
import com.mincheol.metrobusalarm.model.StopPoint;
import com.mincheol.metrobusalarm.net.BusApi;
import com.mincheol.metrobusalarm.net.SeoulSubwayApi;

import java.util.ArrayList;
import java.util.List;

/**
 * Foreground Service: 화면이 꺼져 있거나 음악/영상 재생 중에도
 * GPS + 실시간 API(지하철 서울 열린데이터광장 / 버스 공공데이터포털) 이중 확인으로
 * 환승역·도착역(정류장) 알림을 이어폰 TTS + 진동으로 보낸다.
 */
public class AlarmForegroundService extends Service {
    public static final String ACTION_START = "com.mincheol.metrobusalarm.action.START";
    public static final String ACTION_STOP = "com.mincheol.metrobusalarm.action.STOP";
    public static final String ACTION_DISMISS = "com.mincheol.metrobusalarm.action.DISMISS";
    public static final String ACTION_NEXT_LEG = "com.mincheol.metrobusalarm.action.NEXT_LEG";
    /** v2.7: 도착 후 자동 종료 카운트다운 10초 연장 (사용자 버튼 조작 → 타이머 리셋) */
    public static final String ACTION_EXTEND = "com.mincheol.metrobusalarm.action.EXTEND";
    public static final String EXTRA_PLAN = "extra_plan_json";

    private static final String CH_MONITOR = "metro_monitor";
    private static final String CH_ALARM = "metro_alarm";
    private static final int NOTIF_MONITOR = 1001;
    private static final int NOTIF_ALARM = 1002;
    /** v2.7: 자동 종료 완료 안내 알림 */
    private static final int NOTIF_DONE = 1003;
    private static final long TICK_MS = 2000L;
    private static final long LIVE_POLL_MS = 15000L;
    /** v2.7: 자동 종료 카운트다운 갱신 주기 (남은 시간 표시·종료 판정 정밀도) */
    private static final long ARRIVAL_COUNTDOWN_MS = 200L;

    private static class LiveResult {
        boolean hasIdx = false;
        double idx = -1;
        boolean express = false;
        boolean busLive = false;
        int busLocationNo = -1;
        String text = "";
        long timeMs = 0L;
        // v2.2: 내 열차 위치(서울 realtimePosition) 상세
        String trainNo = "";
        String posStation = "";
        String posNext = "";
        String posStatus = "";
        int posStopIndex = -1;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AppPrefs prefs;
    private SubwayRepository repo;
    private AudioAlertPlayer player;
    private NotificationManager nm;
    private LocationManager lm;

    private RoutePlan plan;
    /** 구간별 알림 발화 잠금(한 구간 1회 발화 · 같은 구간 재발화 금지) — v2.1 */
    private final AlarmGate gate = new AlarmGate();
    /** v2.2: GPS 기반 구간·역 자동 매칭 추적기 */
    private final RouteAutoMatcher.Tracker tracker = new RouteAutoMatcher.Tracker();
    /** 현재 추적 구간에서 자동 매칭된 역 인덱스 */
    private int matchStopIndex = 0;
    private boolean trackerMatchedOnLeg = false;
    /** 현재 구간 감시 시작 시각 (출발역 기준 알림의 출발 판정 타임아웃용) */
    private long legStartMs = 0L;
    // v2.4: 실시간 기준 도착 예정 시각의 기준 시각(anchor) — 기준 역(leg/stop)이 바뀔 때만 현재 시각으로 갱신한다.
    //       (정차 중 매 틱마다 now를 더하면 예정 시각이 1분씩 밀리므로)
    private int etaAnchorLeg = -1;
    private int etaAnchorStop = -1;
    private long etaAnchorMs = 0L;
    private boolean livePolling = false;
    private long lastLivePollMs = 0L;
    private volatile LiveResult live;
    private Location lastLoc;
    private long lastLocTimeMs = 0L;
    private String lastNotifText = "";
    private String statusLine = "위치를 확인하는 중…";
    private boolean startedForeground = false;

    // ---------- v2.7: 도착역 도착 알림 · 10초 무동작 자동 종료 ----------
    /** 도착 후 10초 무동작 자동 종료 상태머신 (최종 도착역에서만 arm) */
    private final ArrivalAutoStopController autoStop = new ArrivalAutoStopController();
    /** 현재 표시 중인 도착 알림 제목 ("병점역 도착 · 내리세요") */
    private String arrivalTitle = "";
    /** 도착 알림 상세 줄 ("⏳ 8초 후 자동 종료 · 움직이면 다시 10초" / 환승 안내) */
    private String arrivalDetail = "";
    /** 자동 종료 완료 알림에 쓰는 역 이름 ("병점역") */
    private String arrivalStopLabel = "";
    /** 가속도 센서 (TYPE_LINEAR_ACCELERATION 없으면 TYPE_ACCELEROMETER 델타 사용) */
    private SensorManager sensorManager;
    private boolean motionLinear = false;
    private float[] lastAccel = null;
    /** v2.7: 도착 후 10초 카운트다운 동안 화면이 꺼져(도즈)도 타이머가 제때 돌도록 잠시 CPU를 깨워 둔다. */
    private PowerManager.WakeLock arrivalWakeLock;

    private final Runnable arrivalCountdownRunnable = new Runnable() {
        @Override
        public void run() {
            if (!autoStop.isArmed()) return;
            long now = SystemClock.elapsedRealtime();
            ArrivalAutoStopController.StopReason reason = autoStop.evaluateStop(now);
            if (reason != ArrivalAutoStopController.StopReason.NONE) {
                performAutoStop(reason);
                return;
            }
            refreshArrivalCountdown(now);
            handler.postDelayed(this, ARRIVAL_COUNTDOWN_MS);
        }
    };

    private final SensorEventListener motionListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            try {
                if (!autoStop.isArmed() || autoStop.shouldStop()) return;
                float[] v = event.values;
                if (v == null || v.length < 3) return;
                float magnitude;
                if (event.sensor.getType() == Sensor.TYPE_LINEAR_ACCELERATION) {
                    magnitude = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
                } else {
                    // TYPE_ACCELEROMETER: 중력(9.8m/s²) 성분을 뺀 직전 샘플과의 차이 = 간단한 고역 통과 필터
                    if (lastAccel == null) {
                        lastAccel = new float[]{v[0], v[1], v[2]};
                        return;
                    }
                    float dx = v[0] - lastAccel[0];
                    float dy = v[1] - lastAccel[1];
                    float dz = v[2] - lastAccel[2];
                    lastAccel[0] = v[0];
                    lastAccel[1] = v[1];
                    lastAccel[2] = v[2];
                    magnitude = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                }
                long now = SystemClock.elapsedRealtime();
                if (autoStop.onMotion(now, magnitude, motionLinear)) {
                    refreshArrivalCountdown(now); // 움직임 감지 → 10초 타이머 리셋
                }
            } catch (Exception ignored) {
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (Exception ignored) {
            }
            if (plan != null) handler.postDelayed(this, TICK_MS);
        }
    };

    private final LocationListener locListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location location) {
            if (location != null) {
                lastLoc = location;
                lastLocTimeMs = System.currentTimeMillis();
                // v2.7: 도착 후 자동 종료 타이머 — GPS가 의미 있게 이동하면 타이머 리셋, 도착역에서 400m 이상 멀어지면 종료
                if (autoStop.isArmed()) {
                    try {
                        long now = SystemClock.elapsedRealtime();
                        autoStop.onLocation(now, location.getLatitude(), location.getLongitude(),
                                location.hasAccuracy() ? location.getAccuracy() : 0f);
                        ArrivalAutoStopController.StopReason reason = autoStop.stopReason();
                        if (reason != ArrivalAutoStopController.StopReason.NONE) {
                            performAutoStop(reason);
                        } else {
                            refreshArrivalCountdown(now);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) {
        }

        @Override
        public void onProviderEnabled(String provider) {
        }

        @Override
        public void onProviderDisabled(String provider) {
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new AppPrefs(this);
        repo = SubwayRepository.get(this);
        player = new AudioAlertPlayer(this);
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        createChannels();
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel mon = new NotificationChannel(CH_MONITOR, getString(R.string.channel_monitor_name), NotificationManager.IMPORTANCE_LOW);
            mon.setDescription(getString(R.string.channel_monitor_desc));
            mon.setShowBadge(false);
            mon.setSound(null, null);
            mon.enableVibration(false);
            mon.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(mon);

            NotificationChannel alarm = new NotificationChannel(CH_ALARM, getString(R.string.channel_alarm_name), NotificationManager.IMPORTANCE_HIGH);
            alarm.setDescription(getString(R.string.channel_alarm_desc));
            alarm.setSound(null, null); // 소리는 TTS·ToneGenerator로 직접 재생
            alarm.enableVibration(false); // 진동은 Vibrator로 직접 제어
            alarm.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(alarm);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopEverything();
            return START_NOT_STICKY;
        }
        if (ACTION_DISMISS.equals(action)) {
            dismissAlarm();
            return START_NOT_STICKY;
        }
        if (ACTION_NEXT_LEG.equals(action)) {
            goNextLeg(false);
            return START_NOT_STICKY;
        }
        if (ACTION_EXTEND.equals(action)) {
            extendArrivalTimer();
            return START_NOT_STICKY;
        }

        String json = intent == null ? null : intent.getStringExtra(EXTRA_PLAN);
        RoutePlan p = RoutePlan.fromJson(json);
        if (p == null || p.legs.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        plan = p;
        gate.reset();
        tracker.reset();
        matchStopIndex = 0;
        trackerMatchedOnLeg = false;
        legStartMs = System.currentTimeMillis();
        etaAnchorLeg = -1;
        etaAnchorStop = -1;
        etaAnchorMs = 0L;
        try {
            player.stop();
        } catch (Exception ignored) {
        }
        // v2.7: 이전 경로의 도착 알림·자동 종료 타이머 정리
        handler.removeCallbacks(arrivalCountdownRunnable);
        stopMotionDetection();
        autoStop.reset();
        arrivalTitle = "";
        arrivalDetail = "";
        arrivalStopLabel = "";
        live = null;
        lastLivePollMs = 0L;
        livePolling = false;
        lastNotifText = "";
        statusLine = "출발 준비 중…";
        lastLoc = null;
        lastLocTimeMs = 0L;

        AlarmState.running = true;
        AlarmState.legCount = plan.legs.size();
        AlarmState.legIndex = 0;
        AlarmState.title = plan.shortTitle();
        AlarmState.alarming = false;
        AlarmState.status = statusLine;
        AlarmState.live = "";
        AlarmState.arrivalActive = false;
        AlarmState.arrivalTitle = "";
        AlarmState.arrivalDetail = "";
        AlarmState.arrivalCountdownSec = -1;
        AlarmState.plan = plan;
        AlarmState.matchText = "";
        AlarmState.etaTransfer = "";
        AlarmState.etaDest = "";
        AlarmState.curStopIndex = 0;
        AlarmState.trainPosText = "";
        AlarmState.myTrainActive = false;
        AlarmState.myTrainLat = 0.0;
        AlarmState.myTrainLng = 0.0;

        startForegroundCompat(buildMonitorNotification(statusLine));
        startLocationUpdates();
        handler.removeCallbacks(tickRunnable);
        handler.postDelayed(tickRunnable, 800L);
        return START_NOT_STICKY;
    }

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void startForegroundCompat(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29 && hasLocationPermission()) {
                startForeground(NOTIF_MONITOR, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_MONITOR, notification);
            }
            startedForeground = true;
        } catch (Exception e) {
            try {
                startForeground(NOTIF_MONITOR, notification);
                startedForeground = true;
            } catch (Exception ignored) {
            }
        }
    }

    private void startLocationUpdates() {
        if (lm == null || !hasLocationPermission()) return;
        try {
            Location l = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (l == null) l = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            if (l != null) {
                lastLoc = l;
                lastLocTimeMs = System.currentTimeMillis();
            }
        } catch (Exception ignored) {
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, locListener, Looper.getMainLooper());
        } catch (Exception ignored) {
        }
        try {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, locListener, Looper.getMainLooper());
        } catch (Exception ignored) {
        }
    }

    private void stopLocationUpdates() {
        if (lm == null) return;
        try {
            lm.removeUpdates(locListener);
        } catch (Exception ignored) {
        }
    }

    private PendingIntent servicePendingIntent(String action, int requestCode) {
        Intent i = new Intent(this, AlarmForegroundService.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, requestCode, i, flags);
    }

    private PendingIntent contentPendingIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, i, flags);
    }

    private Notification buildMonitorNotification(String text) {
        String title = "하차 알림 감시 중 · " + (plan == null ? "" : plan.shortTitle());
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH_MONITOR)
                .setSmallIcon(R.drawable.ic_stat_alarm)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setColor(0xFF5B8DEF)
                .setContentIntent(contentPendingIntent())
                .addAction(R.drawable.ic_stat_alarm, getString(R.string.action_dismiss), servicePendingIntent(ACTION_DISMISS, 11))
                .addAction(R.drawable.ic_stat_alarm, getString(R.string.action_next_leg), servicePendingIntent(ACTION_NEXT_LEG, 12))
                .addAction(R.drawable.ic_stat_alarm, getString(R.string.action_stop), servicePendingIntent(ACTION_STOP, 13));
        return b.build();
    }

    private void buildAlarmNotification(String title, String speech, boolean hasNextLeg) {
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH_ALARM)
                .setSmallIcon(R.drawable.ic_stat_alarm)
                .setContentTitle(title)
                .setContentText(speech)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(speech))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(0)
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setColor(0xFFFF7F66)
                .setContentIntent(contentPendingIntent())
                .addAction(R.drawable.ic_stat_alarm, getString(R.string.action_dismiss), servicePendingIntent(ACTION_DISMISS, 21));
        if (hasNextLeg) {
            b.addAction(R.drawable.ic_stat_alarm, getString(R.string.action_next_leg), servicePendingIntent(ACTION_NEXT_LEG, 22));
        }
        b.addAction(R.drawable.ic_stat_alarm, getString(R.string.action_stop), servicePendingIntent(ACTION_STOP, 23));
        if (nm != null) nm.notify(NOTIF_ALARM, b.build());
    }

    private void updateMonitorNotification(String text) {
        if (!startedForeground) return;
        if (text == null) text = "";
        if (text.equals(lastNotifText)) return;
        lastNotifText = text;
        if (nm != null) nm.notify(NOTIF_MONITOR, buildMonitorNotification(text));
    }

    /**
     * v2.7: 도착역 도착 알림(잠금 화면·헤드업). 제목 "병점역 도착 · 내리세요", 본문에 카운트다운/안내.
     * 최종 도착역(hasAutoStop)이면 [＋10초 연장] [알림 종료], 환승역이면 [다음 구간 시작]을 함께 보여 준다.
     */
    private void buildArrivalNotification(String title, String detail, boolean hasAutoStop, boolean hasNextLeg) {
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH_ALARM)
                .setSmallIcon(R.drawable.ic_stat_alarm)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(detail))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(0)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setColor(0xFFFF7F66)
                .setContentIntent(contentPendingIntent());
        if (hasAutoStop) {
            b.addAction(R.drawable.ic_stat_alarm, getString(R.string.action_extend), servicePendingIntent(ACTION_EXTEND, 31));
        }
        if (hasNextLeg) {
            b.addAction(R.drawable.ic_stat_alarm, getString(R.string.action_next_leg), servicePendingIntent(ACTION_NEXT_LEG, 32));
        }
        if (hasAutoStop) {
            b.addAction(R.drawable.ic_stat_alarm, getString(R.string.action_stop), servicePendingIntent(ACTION_STOP, 33));
        } else {
            b.addAction(R.drawable.ic_stat_alarm, getString(R.string.action_dismiss), servicePendingIntent(ACTION_DISMISS, 34));
        }
        if (nm != null) nm.notify(NOTIF_ALARM, b.build());
    }

    /** v2.7: 자동 종료 완료 안내를 1회 표시 (완료 알림으로 전환). */
    private void notifyAutoStopped(String msg) {
        if (nm == null || msg == null || msg.isEmpty()) return;
        try {
            NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH_MONITOR)
                    .setSmallIcon(R.drawable.ic_stat_alarm)
                    .setContentTitle("하차 알림 자동 종료")
                    .setContentText(msg)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(msg))
                    .setAutoCancel(true)
                    .setOngoing(false)
                    .setOnlyAlertOnce(true)
                    .setColor(0xFF5B8DEF)
                    .setContentIntent(contentPendingIntent());
            nm.notify(NOTIF_DONE, b.build());
        } catch (Exception ignored) {
        }
    }

    private boolean hasFreshFix() {
        return lastLoc != null && (System.currentTimeMillis() - lastLocTimeMs) < 120000L;
    }

    private double fixLat() {
        return hasFreshFix() ? lastLoc.getLatitude() : 0.0;
    }

    private double fixLng() {
        return hasFreshFix() ? lastLoc.getLongitude() : 0.0;
    }

    private static int indexOfStop(RouteLeg leg, String name) {
        if (name == null) return -1;
        String n = name.trim();
        for (int i = 0; i < leg.stops.size(); i++) {
            StopPoint s = leg.stops.get(i);
            if (s.name.equals(n) || s.name.equals(n + "역") || (n.endsWith("역") && s.name.equals(n.substring(0, n.length() - 1)))) {
                return i;
            }
        }
        return -1;
    }

    private void tick() {
        if (plan == null) return;
        final long now = System.currentTimeMillis();
        final boolean hasFix = hasFreshFix();
        final double lat = fixLat();
        final double lng = fixLng();
        AlarmState.plan = plan;

        // ---------- v2.2: GPS 기반 구간·역 자동 매칭 ----------
        // 예: 여의도 → 신길 → 병점 경로에서 현재 위치가 영등포·안양이면 1구간(5호선 여의도→신길)을
        // 건너뛰고 해당 구간(1호선)의 현재 역부터 바로 추적한다 (뒷북 알림 방지).
        trackerMatchedOnLeg = false;
        if (hasFix) {
            RouteAutoMatcher.Match match = tracker.update(plan.legs, lat, lng);
            if (match.valid() && match.legIndex > gate.legIndex() && !gate.isAlarming() && !gate.isArrivalAlarming()) {
                gate.jumpTo(match.legIndex);
                legStartMs = now;
                live = null;
                lastLivePollMs = 0L;
                livePolling = false;
                lastNotifText = "";
                clearArrivalState();
                if (nm != null) nm.cancel(NOTIF_ALARM);
                try {
                    player.stop();
                } catch (Exception ignored) {
                }
            }
            if (match.valid() && match.legIndex == gate.legIndex()) {
                matchStopIndex = match.stopIndex;
                trackerMatchedOnLeg = true;
            }
        }

        final int legIdx = gate.legIndex();
        if (legIdx >= plan.legs.size()) {
            stopEverything();
            return;
        }
        final RouteLeg leg = plan.legs.get(legIdx);
        final boolean lastLeg = legIdx == plan.legs.size() - 1;
        final int threshold = lastLeg ? prefs.getDestThreshold() : prefs.getTransferThreshold();
        final double radius = leg.isBus() ? prefs.getBusRadius() : prefs.getSubwayRadius();
        final AlarmLogic.Progress prog = hasFix ? AlarmLogic.routeProgress(leg.stops, lat, lng) : null;

        // v2.3: GPS 자동 매칭 역과 실시간 열차 위치(realtimePosition)를 하나의 기준 역으로 통일한다.
        // (예: GPS 명학역 vs 실시간 0680 열차 군포 도착 → 더 진행된 실시간 군포역을 기준으로)
        final boolean liveFreshNow = live != null && live.hasIdx && (now - live.timeMs) < 60000L;
        final PositionResolver.Basis basis = PositionResolver.resolve(
                trackerMatchedOnLeg, matchStopIndex,
                liveFreshNow, live != null ? live.posStopIndex : -1,
                leg.stops == null ? 0 : leg.stops.size());

        // 실시간 API 폴링 (15초 간격, 백그라운드 스레드)
        // v2.7: 사전 알림이 울리는 중에도 도착 판정을 위해 도착 알림 전까지는 계속 폴링한다.
        if (!gate.isArrivalAlarming() && now - lastLivePollMs > LIVE_POLL_MS && !livePolling) {
            startLivePoll(leg, prog, legIdx);
        }

        final int alight = leg.alightIndex();
        final long legElapsedMs = legStartMs > 0 ? Math.max(0L, now - legStartMs) : 0L;
        final double distToAlight = (hasFix && !leg.stops.isEmpty())
                ? SubwayRepository.haversineMeters(lat, lng,
                        leg.stops.get(Math.min(alight, leg.stops.size() - 1)).lat,
                        leg.stops.get(Math.min(alight, leg.stops.size() - 1)).lng)
                : -1.0;

        // ---------- v2.7: 사전 알림 이후 — 도착역 도착 알림 · 자동 종료 ----------
        if (gate.isFired() || gate.isArrivalAlarming() || gate.isArrivalFired()) {
            if (gate.isArrivalAlarming()) {
                // 도착 알림 표시 중 — 카운트다운·자동 종료 판정은 arrivalCountdownRunnable 이 갱신한다
                AlarmState.status = statusLine;
                return;
            }
            if (gate.isArrivalFired()) {
                // 도착 알림을 사용자가 꺼 둔 상태 (환승 구간에서 다음 구간 시작 대기)
                statusLine = "🔕 도착 알림이 꺼졌습니다. '다음 구간 시작'을 누르면 다음 구간을 감시합니다.";
                updateMonitorNotification(statusLine);
                AlarmState.status = statusLine;
                return;
            }
            // 사전 알림은 발화됨·도착 알림은 아직: 실제로 도착역에 도착했는지 확인한다
            if (isArrivedAtAlight(leg, prog, liveFreshNow, now, distToAlight, radius)) {
                if (!lastLeg && prefs.isAutoNextLeg()) {
                    // 기존 자동 전환 옵션 유지: 환승역 도착이 확인되면 다음 구간으로 넘어간다
                    goNextLeg(true);
                    return;
                }
                fireArrivalAlarm(leg, lastLeg);
                return;
            }
            if (gate.isAlarming()) {
                // 사전 알림이 아직 울리는 중 — 기존 사전 알림 상태 유지
                AlarmState.status = statusLine;
                return;
            }
            statusLine = "🔕 알람이 꺼졌습니다. " + (lastLeg ? "'종료'를 누르면 감시를 끝냅니다." : "'다음 구간 시작'을 누르면 다음 구간을 감시합니다.");
            updateMonitorNotification(statusLine);
            AlarmState.status = statusLine;
            return;
        }

        boolean trigger = false;
        String currentText = "";
        String targetText = "";
        double displayIdx = -1.0;

        if (!leg.isBus()) {
            // ---------------- 지하철 ----------------
            boolean liveIdxOk = live != null && live.hasIdx && (now - live.timeMs) < 60000L;
            double gpsIdx = (prog != null && prog.valid) ? prog.index : -1.0;
            double curIdx = -1.0;
            final int trackerGpsIdx = trackerMatchedOnLeg ? matchStopIndex : -1;
            if (liveIdxOk) {
                if (gpsIdx < 0) {
                    curIdx = live.idx;
                } else if (basis.valid && basis.fromLive && live.posStopIndex >= 0 && live.posStopIndex > trackerGpsIdx) {
                    // v2.3: 실시간 열차가 GPS 자동 매칭보다 더 진행된 역이면 평균 내지 않고 실시간 위치를 그대로 기준으로
                    curIdx = live.idx;
                } else if (Math.abs(live.idx - gpsIdx) > 2.0) {
                    // GPS가 터널 등에서 표류하거나 실시간 위치와 크게 어긋나면 실시간 열차 위치를 신뢰
                    curIdx = live.idx;
                } else {
                    curIdx = (gpsIdx + live.idx) / 2.0;
                }
            } else {
                curIdx = gpsIdx;
            }
            if (basis.valid) {
                if (basis.fromLive) {
                    curIdx = Math.max(curIdx, live == null ? basis.stopIndex : live.idx);
                } else {
                    curIdx = Math.max(curIdx, (double) basis.stopIndex);
                }
            }
            displayIdx = curIdx;
            boolean expressMode = liveIdxOk && live.express;
            if (expressMode) {
                int triggerStop = AlarmLogic.expressTriggerIndex(leg, threshold);
                if (triggerStop >= 0) {
                    if (triggerStop == 0 && alight > 0) {
                        // v2.1: 기준이 출발역이면 출발이 확인될 때까지 기다린다
                        trigger = AlarmLogic.originDepartureGate(curIdx, distToAlight, radius, legElapsedMs);
                        targetText = leg.stops.get(triggerStop).name + "역 출발 후 알림 (급행 " + threshold + "역 전)";
                    } else {
                        boolean byProg = curIdx >= 0 && curIdx >= triggerStop - 0.15;
                        boolean byGeo = hasFix && SubwayRepository.haversineMeters(lat, lng, leg.stops.get(triggerStop).lat, leg.stops.get(triggerStop).lng) <= radius;
                        trigger = byProg || byGeo;
                        targetText = leg.stops.get(triggerStop).name + "역 (급행 " + threshold + "역 전)";
                    }
                } else {
                    expressMode = false;
                }
            }
            if (!expressMode) {
                int triggerIdx = Math.min(leg.stops.size() - 1, AlarmLogic.triggerStopIndex(alight, threshold));
                if (AlarmLogic.triggerIsAtOrigin(alight, threshold)) {
                    // v2.1: 1~2역 구간처럼 기준 정류장이 출발역이면, 출발역에 정차 중 바로 울리지 않고
                    // 실제로 출발했거나(진행률) 도착(환승)역에 가까워졌을 때만 울린다.
                    trigger = AlarmLogic.originDepartureGate(curIdx, distToAlight, radius, legElapsedMs);
                    targetText = leg.stops.get(triggerIdx).name + "역 출발 후 알림";
                } else {
                    AlarmLogic.Progress lp = new AlarmLogic.Progress();
                    lp.valid = curIdx >= 0;
                    lp.index = curIdx;
                    boolean byProg = lp.valid && AlarmLogic.shouldTriggerByProgress(lp, alight, threshold);
                    boolean byGeo = hasFix && AlarmLogic.shouldTriggerByGeofence(leg.stops, lat, lng, alight, threshold, radius);
                    trigger = byProg || byGeo;
                    targetText = leg.stops.get(triggerIdx).name + "역 (" + threshold + "역 전)";
                }
            }
            if (curIdx >= 0) {
                int i = Math.max(0, Math.min(leg.stops.size() - 1, (int) Math.floor(curIdx)));
                double frac = curIdx - i;
                if (frac > 0.25 && frac < 0.8 && i + 1 < leg.stops.size()) {
                    currentText = leg.stops.get(i).name + " → " + leg.stops.get(i + 1).name + " 이동 중";
                } else {
                    currentText = leg.stops.get(i).name + " 부근";
                }
            } else {
                currentText = hasFix ? "경로에서 벗어남" : "위치 확인 중";
            }
            if (hasFix && prog != null && prog.valid && !expressMode) {
                // 정상 진행
            }
        } else {
            // ---------------- 버스 ----------------
            displayIdx = (prog != null && prog.valid) ? prog.index : -1.0;
            boolean geoAlight = hasFix && AlarmLogic.withinAlightRadius(leg, lat, lng, radius);
            boolean geoBefore = hasFix && leg.stops.size() >= 3
                    && AlarmLogic.shouldTriggerByGeofence(leg.stops, lat, lng, alight, threshold, radius);
            boolean progTrig = false;
            if (prog != null && prog.valid) {
                if (leg.stops.size() >= 3) {
                    progTrig = AlarmLogic.shouldTriggerByProgress(prog, alight, threshold);
                } else {
                    // 정류장 순서 정보가 없는 GPS 전용 모드: 하차 정류장 반경 도달 시 발화
                    progTrig = false;
                }
            }
            boolean liveTrig = live != null && live.busLive && live.busLocationNo >= 0
                    && live.busLocationNo <= threshold && (now - live.timeMs) < 45000L;
            boolean liveOk = liveTrig && (!hasFix || SubwayRepository.haversineMeters(lat, lng, leg.toLat, leg.toLng) <= 3500);
            trigger = geoAlight || geoBefore || progTrig || liveOk;

            int trigIdx = Math.min(leg.stops.size() - 1, AlarmLogic.triggerStopIndex(alight, threshold));
            if (leg.stops.size() >= 3) {
                if (AlarmLogic.triggerIsAtOrigin(alight, threshold)) {
                    // v2.1: 기준 정류장이 승차 정류장이면 실제 출발(진행) 후에만 울린다
                    double pIdx = (prog != null && prog.valid) ? prog.index : -1.0;
                    trigger = AlarmLogic.originDepartureGate(pIdx, distToAlight, radius, legElapsedMs);
                    targetText = leg.stops.get(trigIdx).name + " 정류장 출발 후 알림";
                } else {
                    targetText = leg.stops.get(trigIdx).name + " 정류장 (" + threshold + "정류장 전)";
                }
            } else {
                targetText = leg.toName + " 정류장 (반경 " + (int) radius + "m)";
            }
            if (hasFix && leg.toLat != 0.0) {
                double d = SubwayRepository.haversineMeters(lat, lng, leg.toLat, leg.toLng);
                currentText = "하차 정류장까지 " + (d >= 1000 ? String.format("%.1fkm", d / 1000.0) : Math.round(d) + "m");
            } else {
                currentText = "위치 확인 중";
            }
        }

        // ---------- v2.3: 남은 시간(ETA) · 위치 반영 · 내 열차 위치 (모두 같은 기준 역 basis 사용) ----------
        int etaStopIdx;
        if (basis.valid) {
            etaStopIdx = basis.stopIndex;
        } else {
            etaStopIdx = displayIdx >= 0 ? (int) Math.floor(displayIdx) : 0;
        }
        etaStopIdx = Math.max(0, Math.min(leg.stops.size() - 1, etaStopIdx));
        boolean expressTrain = !leg.isBus() && liveFreshNow && live.express;
        EtaCalculator.Eta eta = EtaCalculator.calculate(plan.legs, legIdx, etaStopIdx, expressTrain);
        // v2.4: 실시간 기준 도착 예정 시각 — 기준 역이 바뀐 순간을 anchor로 계산한다.
        if (etaAnchorLeg != legIdx || etaAnchorStop != etaStopIdx || etaAnchorMs <= 0L) {
            etaAnchorLeg = legIdx;
            etaAnchorStop = etaStopIdx;
            etaAnchorMs = now;
        }
        String etaTransferText = EtaCalculator.transferTextAt(eta, leg, etaAnchorMs);
        String etaDestText = EtaCalculator.destTextAt(eta, leg, etaAnchorMs);
        String matchText = basis.valid ? RouteAutoMatcher.reflectBanner(leg, etaStopIdx) : "";

        // 내 열차 마커 좌표·위치 문구: 기준 역이 실시간 위치면 실시간 문구, GPS 자동 매칭이면 GPS 문구
        if (basis.valid && basis.fromLive && live != null && live.posStopIndex >= 0) {
            double idx = Math.max(0.0, Math.min(leg.stops.size() - 1.0, live.idx));
            AlarmState.myTrainLat = pointLat(leg, idx);
            AlarmState.myTrainLng = pointLng(leg, idx);
            AlarmState.myTrainActive = true;
            String curSt = AlarmLogic.stationWithSuffix(leg.stops.get(etaStopIdx).name, false);
            String nextSt = AlarmLogic.stationWithSuffix(live.posNext, false);
            String head = "현재 위치: " + leg.lineLabel() + " " + curSt;
            if ("도착".equals(live.posStatus) || "진입".equals(live.posStatus)) {
                AlarmState.trainPosText = head + " " + live.posStatus + " 중";
            } else if (!nextSt.isEmpty()) {
                AlarmState.trainPosText = head + " → " + nextSt + " 방향 이동 중";
            } else {
                AlarmState.trainPosText = head + " 부근 이동 중";
            }
        } else if (basis.valid) {
            double idx = Math.max(basis.stopIndex, displayIdx >= 0 ? displayIdx : basis.stopIndex);
            idx = Math.max(0.0, Math.min(leg.stops.size() - 1.0, idx));
            AlarmState.myTrainLat = pointLat(leg, idx);
            AlarmState.myTrainLng = pointLng(leg, idx);
            AlarmState.myTrainActive = true;
            boolean bus = leg.isBus();
            int bIdx = basis.stopIndex;
            String curSt = RouteAutoMatcher.stationLabel(leg.stops.get(bIdx).name, bus);
            if (bIdx < leg.stops.size() - 1) {
                String nextSt = RouteAutoMatcher.stationLabel(leg.stops.get(bIdx + 1).name, bus);
                AlarmState.trainPosText = "현재 위치: " + leg.lineLabel() + " " + curSt + " → " + nextSt + " 방향 이동 중 (GPS)";
            } else {
                AlarmState.trainPosText = "현재 위치: " + leg.lineLabel() + " " + curSt + " 도착 (GPS)";
            }
        } else {
            AlarmState.myTrainActive = false;
            AlarmState.trainPosText = "";
        }
        AlarmState.plan = plan;
        AlarmState.curStopIndex = etaStopIdx;
        AlarmState.matchText = matchText;
        AlarmState.etaTransfer = etaTransferText;
        AlarmState.etaDest = etaDestText;

        // v2.3: 상태(status)에는 기본 상태 줄만 담는다. ETA · 현재 위치 반영 줄은 화면의 전용 줄과
        // 모니터 알림에서 StatusFormatter가 정확히 1번씩만 조합한다 (v2.2 중복 표시 제거).
        StringBuilder status = new StringBuilder();
        status.append(leg.lineLabel()).append(" ").append(leg.fromName).append(" → ").append(leg.toName).append("\n");
        if (!currentText.isEmpty()) status.append("현재: ").append(currentText).append(" · ");
        status.append("다음 알림: ").append(targetText);
        if (!leg.isBus() && !prefs.getSeoulKey().isEmpty()) {
            status.append("\n").append(live != null && live.text != null && !live.text.isEmpty() ? live.text : "실시간 확인 중…");
        } else if (leg.isBus() && !prefs.getDataKey().isEmpty()) {
            status.append("\n").append(live != null && live.text != null && !live.text.isEmpty() ? live.text : "실시간 확인 중…");
        } else {
            status.append("\nGPS 지오펜스 단독 모드 (API 키 없음)");
        }
        String statusBase = status.toString();
        // 모니터 알림 본문: 상태 + ETA + 위치 반영이 각각 1번씩만 들어간다.
        String notifText = StatusFormatter.notificationText(statusBase, matchText, etaTransferText, etaDestText);
        statusLine = notifText;
        updateMonitorNotification(notifText);
        AlarmState.status = statusBase;
        AlarmState.live = live == null ? "" : (live.text == null ? "" : live.text);
        AlarmState.legIndex = legIdx;
        AlarmState.legCount = plan.legs.size();
        AlarmState.title = plan.shortTitle();
        AlarmState.alarming = false;

        if (trigger && gate.canFire()) {
            fireAlarm(leg, lastLeg, threshold);
        }
    }

    private static double pointLat(RouteLeg leg, double idx) {
        int last = leg.stops.size() - 1;
        double clamped = Math.max(0.0, Math.min(last, idx));
        int i0 = (int) Math.floor(clamped);
        int i1 = Math.min(last, i0 + 1);
        double f = clamped - i0;
        StopPoint a = leg.stops.get(i0), b = leg.stops.get(i1);
        return a.lat + (b.lat - a.lat) * f;
    }

    private static double pointLng(RouteLeg leg, double idx) {
        int last = leg.stops.size() - 1;
        double clamped = Math.max(0.0, Math.min(last, idx));
        int i0 = (int) Math.floor(clamped);
        int i1 = Math.min(last, i0 + 1);
        double f = clamped - i0;
        StopPoint a = leg.stops.get(i0), b = leg.stops.get(i1);
        return a.lng + (b.lng - a.lng) * f;
    }

    private void fireAlarm(RouteLeg leg, boolean lastLeg, int threshold) {
        // 같은 구간에서 이미 발화했거나 알람 중이면 다시 울리지 않는다 (중복 발화 잠금)
        if (!gate.markFired()) return;
        int legIdx = gate.legIndex();
        // 이전 알림의 잔여 진동·TTS·포커스를 먼저 정지한 뒤 1회만 재생
        try {
            player.stop();
        } catch (Exception ignored) {
        }
        RouteLeg nextLeg = lastLeg ? null : plan.legs.get(legIdx + 1);
        String speech = AlarmLogic.buildAnnouncement(!lastLeg, threshold, leg.toName, leg.isBus(), nextLeg);
        player.play(speech, prefs.isTtsEnabled(), prefs.isRepeatVibrate(), prefs.isSoundWithoutEarphones());
        String title;
        if (lastLeg) {
            title = leg.isBus() ? "하차 정류장 · " + leg.toName : "도착역 · " + leg.toName + "역";
        } else {
            title = leg.isBus() ? "환승 정류장 · " + leg.toName : "환승역 · " + leg.toName + "역";
        }
        buildAlarmNotification(title, speech, !lastLeg);
        statusLine = "🔔 " + speech;
        updateMonitorNotification(statusLine);
        AlarmState.status = statusLine;
        AlarmState.alarming = true;
    }

    // ================= v2.7: 도착역 도착 알림 · 10초 무동작 자동 종료 =================

    /**
     * 도착역 도착 판정: 실시간 열차/버스가 도착역에 있거나, GPS가 도착역 반경 안이거나,
     * GPS 진행률이 도착역 바로 앞(0.05역 이내)까지 오면 도착으로 본다.
     * (이 메서드는 사전 알림이 이미 발화된 뒤에만 호출된다 — 출발역 즉시 발화 불가)
     */
    private boolean isArrivedAtAlight(RouteLeg leg, AlarmLogic.Progress prog, boolean liveFreshNow, long now,
                                      double distToAlight, double radius) {
        int alight = leg.alightIndex();
        double progressIndex = (prog != null && prog.valid) ? prog.index : -1.0;
        if (leg.isBus()) {
            boolean busLive = live != null && live.busLive && (now - live.timeMs) < 45000L;
            int locNo = live != null ? live.busLocationNo : -1;
            return AlarmLogic.hasArrivedBus(alight, busLive, locNo, progressIndex, distToAlight, radius);
        }
        int posStopIndex = liveFreshNow && live != null ? live.posStopIndex : -1;
        return AlarmLogic.hasArrivedSubway(alight, liveFreshNow, posStopIndex, progressIndex, distToAlight, radius);
    }

    /**
     * 도착역 도착 알림 발화 (구간당 1회).
     *  - 최종 도착역: "도착역 병점역에 도착했습니다. 지금 내려 주세요." + 10초 무동작 자동 종료 타이머 가동
     *  - 환승역:      "환승역 신길역에 도착했습니다. 1호선으로 갈아타세요." (자동 종료 타이머 없음)
     */
    private void fireArrivalAlarm(RouteLeg leg, boolean lastLeg) {
        if (!gate.markArrivalFired()) return;
        int legIdx = gate.legIndex();
        RouteLeg nextLeg = lastLeg ? null : plan.legs.get(legIdx + 1);
        // 자동 종료 타이머는 단조 시계(elapsedRealtime)로 계산한다 (벽시계 변경의 영향 없음)
        long now = SystemClock.elapsedRealtime();
        // 사전 알림의 잔여 진동·TTS·포커스를 먼저 정지한 뒤 1회만 재생
        try {
            player.stop();
        } catch (Exception ignored) {
        }
        String speech = AlarmLogic.buildArrivalAnnouncement(!lastLeg, leg.toName, leg.isBus(), nextLeg);
        player.play(speech, prefs.isTtsEnabled(), prefs.isRepeatVibrate(), prefs.isSoundWithoutEarphones());
        String instruction = lastLeg ? "" : AlarmLogic.transferInstruction(nextLeg);
        String title = StatusFormatter.arrivalTitle(leg.toName, leg.isBus(), !lastLeg, instruction);
        arrivalTitle = title;
        arrivalStopLabel = leg.isBus() ? leg.toName + " 정류장" : AlarmLogic.stationWithSuffix(leg.toName, false);
        String detail;
        if (lastLeg) {
            // 최종 도착역에서만 타이머 가동 (환승역은 다음 구간을 타야 하므로 자동 종료하지 않는다)
            autoStop.arm(now, leg.toLat != 0.0 || leg.toLng != 0.0, leg.toLat, leg.toLng);
            startMotionDetection();
            acquireArrivalWakeLock();
            detail = StatusFormatter.arrivalCountdownLine(autoStop.remainingSeconds(now));
        } else {
            detail = instruction.isEmpty() ? "" : "↪ " + instruction;
        }
        arrivalDetail = detail;
        AlarmState.arrivalActive = true;
        AlarmState.arrivalTitle = title;
        AlarmState.arrivalDetail = detail;
        AlarmState.arrivalCountdownSec = lastLeg ? autoStop.remainingSeconds(now) : -1;
        AlarmState.alarming = true;
        statusLine = arrivalStatusText();
        updateMonitorNotification(statusLine);
        AlarmState.status = statusLine;
        buildArrivalNotification(title, detail, lastLeg, !lastLeg);
        handler.removeCallbacks(arrivalCountdownRunnable);
        if (lastLeg) handler.post(arrivalCountdownRunnable);
    }

    private String arrivalStatusText() {
        String t = arrivalTitle == null ? "" : arrivalTitle;
        String d = arrivalDetail == null ? "" : arrivalDetail;
        return d.isEmpty() ? t : t + "\n" + d;
    }

    /**
     * 자동 종료 카운트다운 문구·알림 갱신 (문구가 바뀐 경우에만 notification 갱신).
     * 남은 초가 바뀌거나 움직임으로 타이머가 리셋되면 호출된다.
     */
    private void refreshArrivalCountdown(long now) {
        if (!autoStop.isArmed() || autoStop.shouldStop()) return;
        int sec = autoStop.remainingSeconds(now);
        String detail = StatusFormatter.arrivalCountdownLine(sec);
        boolean secChanged = sec != AlarmState.arrivalCountdownSec;
        if (detail.equals(arrivalDetail) && !secChanged) return;
        arrivalDetail = detail;
        AlarmState.arrivalDetail = detail;
        AlarmState.arrivalCountdownSec = sec;
        statusLine = arrivalStatusText();
        AlarmState.status = statusLine;
        updateMonitorNotification(statusLine);
        buildArrivalNotification(arrivalTitle, detail, true, false);
    }

    /** v2.7: 사용자가 '＋10초 연장' 버튼을 누르면 10초 타이머를 리셋한다. */
    private void extendArrivalTimer() {
        if (!autoStop.isArmed() || autoStop.shouldStop()) return;
        long now = SystemClock.elapsedRealtime();
        if (autoStop.onUserInteraction(now)) {
            refreshArrivalCountdown(now);
        }
    }

    /**
     * v2.7: 10초 무동작(또는 안전 상한 도달)으로 감시 자동 종료.
     * 위치·센서·오디오·진동·foreground 리소스를 모두 해제하고 완료 알림을 1회 표시한다.
     */
    private void performAutoStop(ArrivalAutoStopController.StopReason reason) {
        if (reason == null || reason == ArrivalAutoStopController.StopReason.NONE) return;
        String label = arrivalStopLabel == null ? "" : arrivalStopLabel;
        String msg = StatusFormatter.autoStopMessage(label, reason.name());
        stopEverything();
        AlarmState.status = msg;
        notifyAutoStopped(msg);
    }

    /** v2.7: 도착 알림 관련 상태·타이머·센서를 모두 정리한다. */
    private void clearArrivalState() {
        handler.removeCallbacks(arrivalCountdownRunnable);
        stopMotionDetection();
        releaseArrivalWakeLock();
        autoStop.reset();
        arrivalTitle = "";
        arrivalDetail = "";
        arrivalStopLabel = "";
        AlarmState.arrivalActive = false;
        AlarmState.arrivalTitle = "";
        AlarmState.arrivalDetail = "";
        AlarmState.arrivalCountdownSec = -1;
    }

    /** v2.7: 도착 후 움직임 감지 센서 등록 — TYPE_LINEAR_ACCELERATION 우선, 없으면 TYPE_ACCELEROMETER 델타. */
    private void startMotionDetection() {
        stopMotionDetection();
        try {
            sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            if (sensorManager == null) return;
            Sensor s = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
            motionLinear = s != null;
            if (s == null) s = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (s == null) return; // 센서 미지원 기기: GPS + 10초 타이머만으로 동작 (크래시 없음)
            lastAccel = null;
            sensorManager.registerListener(motionListener, s, SensorManager.SENSOR_DELAY_UI);
        } catch (Exception e) {
            sensorManager = null; // 폴백: 센서 없이 타이머만
        }
    }

    private void stopMotionDetection() {
        try {
            if (sensorManager != null) sensorManager.unregisterListener(motionListener);
        } catch (Exception ignored) {
        }
        sensorManager = null;
        lastAccel = null;
    }

    /** v2.7: 자동 종료 타이머(최대 3분 + 여유) 동안만 partial wake lock 유지. */
    private void acquireArrivalWakeLock() {
        try {
            releaseArrivalWakeLock();
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            arrivalWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MetroAlarm:arrival");
            arrivalWakeLock.setReferenceCounted(false);
            arrivalWakeLock.acquire(ArrivalAutoStopController.MAX_WAIT_MS + 5000L);
        } catch (Exception e) {
            arrivalWakeLock = null;
        }
    }

    private void releaseArrivalWakeLock() {
        try {
            if (arrivalWakeLock != null && arrivalWakeLock.isHeld()) arrivalWakeLock.release();
        } catch (Exception ignored) {
        }
        arrivalWakeLock = null;
    }

    private void dismissAlarm() {
        player.stop();
        boolean wasArrival = gate.isArrivalAlarming();
        gate.dismiss();
        gate.dismissArrival();
        if (nm != null) nm.cancel(NOTIF_ALARM);
        clearArrivalState();
        if (plan == null) {
            stopEverything();
            return;
        }
        if (gate.legIndex() >= plan.legs.size() - 1) {
            stopEverything();
            return;
        }
        // 환승 알림만 끈 상태 → '다음 구간 시작'을 기다리며 감시 유지
        statusLine = wasArrival
                ? "🔕 도착 알림이 꺼졌습니다. '다음 구간 시작'을 누르면 다음 구간을 감시합니다."
                : "🔕 알람이 꺼졌습니다. '다음 구간 시작'을 누르면 다음 구간을 감시합니다.";
        updateMonitorNotification(statusLine);
        AlarmState.status = statusLine;
        AlarmState.alarming = false;
    }

    private void goNextLeg(boolean auto) {
        player.stop();
        gate.dismiss();
        if (nm != null) nm.cancel(NOTIF_ALARM);
        clearArrivalState();
        if (plan == null || gate.legIndex() + 1 >= plan.legs.size()) {
            stopEverything();
            return;
        }
        gate.nextLeg();
        legStartMs = System.currentTimeMillis();
        etaAnchorLeg = -1;
        etaAnchorStop = -1;
        etaAnchorMs = 0L;
        tracker.forceLeg(gate.legIndex(), 0);
        matchStopIndex = 0;
        trackerMatchedOnLeg = false;
        live = null;
        lastLivePollMs = 0L;
        livePolling = false;
        lastNotifText = "";
        int legIdx = gate.legIndex();
        AlarmState.legIndex = legIdx;
        AlarmState.alarming = false;
        AlarmState.matchText = "";
        AlarmState.etaTransfer = "";
        AlarmState.etaDest = "";
        AlarmState.curStopIndex = 0;
        AlarmState.trainPosText = "";
        AlarmState.myTrainActive = false;
        String nextName = plan.legs.get(legIdx).lineLabel();
        if (auto) {
            String speech = "다음 구간을 시작합니다. " + nextName + " " + plan.legs.get(legIdx).fromName + "에서 " + plan.legs.get(legIdx).toName + "까지 안내합니다.";
            player.play(speech, prefs.isTtsEnabled(), false, prefs.isSoundWithoutEarphones());
        }
        statusLine = "▶ 다음 구간 감시를 시작합니다 · " + nextName + " " + plan.legs.get(legIdx).fromName + " → " + plan.legs.get(legIdx).toName;
        updateMonitorNotification(statusLine);
        AlarmState.status = statusLine;
    }

    private void stopEverything() {
        handler.removeCallbacks(tickRunnable);
        clearArrivalState();
        stopLocationUpdates();
        try {
            player.stop();
        } catch (Exception ignored) {
        }
        if (nm != null) {
            nm.cancel(NOTIF_ALARM);
            nm.cancel(NOTIF_MONITOR);
        }
        plan = null;
        gate.reset();
        tracker.reset();
        matchStopIndex = 0;
        trackerMatchedOnLeg = false;
        legStartMs = 0L;
        etaAnchorLeg = -1;
        etaAnchorStop = -1;
        etaAnchorMs = 0L;
        live = null;
        AlarmState.running = false;
        AlarmState.alarming = false;
        AlarmState.status = "";
        AlarmState.live = "";
        AlarmState.title = "";
        AlarmState.plan = null;
        AlarmState.matchText = "";
        AlarmState.etaTransfer = "";
        AlarmState.etaDest = "";
        AlarmState.curStopIndex = 0;
        AlarmState.trainPosText = "";
        AlarmState.myTrainActive = false;
        AlarmState.myTrainLat = 0.0;
        AlarmState.myTrainLng = 0.0;
        startedForeground = false;
        stopForeground(true);
        stopSelf();
    }

    // ---------------- 실시간 API ----------------

    private void startLivePoll(final RouteLeg leg, final AlarmLogic.Progress prog, final int legIdxAtStart) {
        lastLivePollMs = System.currentTimeMillis();
        livePolling = true;
        final String seoulKey = prefs.getSeoulKey();
        final String dataKey = prefs.getDataKey();
        final double gpsIdx = (prog != null && prog.valid) ? prog.index : -1.0;
        new Thread(new Runnable() {
            @Override
            public void run() {
                LiveResult res = null;
                try {
                    if (leg.isBus()) {
                        if (!dataKey.isEmpty()) res = pollBusLive(dataKey, leg);
                    } else {
                        if (!seoulKey.isEmpty() && leg.subwayId > 0) res = pollSubwayLive(seoulKey, leg, gpsIdx);
                    }
                } catch (Exception e) {
                    res = new LiveResult();
                    res.timeMs = System.currentTimeMillis();
                    res.text = "실시간 연결 실패 · GPS 기준 (" + shortMsg(e) + ")";
                }
                final LiveResult fr = res;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        livePolling = false;
                        if (fr != null && legIdxAtStart == gate.legIndex()) {
                            live = fr;
                        }
                    }
                });
            }
        }).start();
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        return m.length() > 40 ? m.substring(0, 40) + "…" : m;
    }

    private LiveResult pollSubwayLive(String key, RouteLeg leg, double gpsIdx) throws Exception {
        List<SeoulSubwayApi.TrainPos> trains = SeoulSubwayApi.getPositions(key, leg.apiLineName);
        SeoulSubwayApi.TrainPos best = null;
        int bestIdx = -1;
        double bestDiff = Double.MAX_VALUE;
        int alight = leg.alightIndex();
        for (SeoulSubwayApi.TrainPos t : trains) {
            int idx = indexOfStop(leg, t.statnNm);
            if (idx < 0) continue;
            // 진행 방향 검증: 다음 역(statnTnm)이 경로상 뒤쪽이면 반대 방향 열차
            int nextIdx = indexOfStop(leg, t.statnTnm);
            if (nextIdx >= 0 && nextIdx < idx) continue;
            double diff;
            if (gpsIdx >= 0) {
                diff = Math.abs(idx - gpsIdx);
            } else {
                // GPS가 없으면 도착역에 가장 가까운(가장 진행된) 열차를 후보로
                diff = (idx <= alight) ? (alight - idx) : 1000.0 + idx;
            }
            if (diff < bestDiff) {
                bestDiff = diff;
                best = t;
                bestIdx = idx;
            }
        }
        LiveResult r = new LiveResult();
        r.timeMs = System.currentTimeMillis();
        if (best == null) {
            r.text = "실시간: 위치가 일치하는 열차 없음 · GPS 기준";
            return r;
        }
        r.hasIdx = true;
        r.idx = bestIdx + ("2".equals(best.trainSttus) ? 0.5 : 0.0);
        // v2.2: 내 열차 위치 마커·문구용 상세 정보
        r.trainNo = best.trainNo == null ? "" : best.trainNo;
        r.posStation = best.statnNm == null ? "" : best.statnNm;
        r.posNext = best.statnTnm == null ? "" : best.statnTnm;
        r.posStatus = best.statusLabel();
        r.posStopIndex = bestIdx;

        // 교차 확인: 다음 역 도착정보에서 같은 열차번호의 종류(급행/일반)와 종착역 확인
        String typeText = "";
        try {
            int nextIdx = Math.min(alight, bestIdx + 1);
            if (nextIdx >= 0 && nextIdx < leg.stops.size()) {
                List<SeoulSubwayApi.Arrival> arr = SeoulSubwayApi.getArrivals(key, leg.stops.get(nextIdx).name);
                for (SeoulSubwayApi.Arrival a : arr) {
                    boolean sameTrain = a.btrainNo != null && !a.btrainNo.isEmpty() && a.btrainNo.equals(best.trainNo);
                    boolean sameLine = leg.subwayId == 0 || String.valueOf(leg.subwayId).equals(a.subwayId);
                    if (sameTrain && sameLine) {
                        r.express = a.isExpress();
                        typeText = " · " + a.typeLabel() + (a.bstatnNm.isEmpty() ? "" : " · " + a.bstatnNm + "행");
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        r.text = "실시간 열차 " + best.trainNo + " · " + best.statnNm + " " + best.statusLabel() + typeText;
        return r;
    }

    private LiveResult pollBusLive(String key, RouteLeg leg) {
        LiveResult r = new LiveResult();
        r.timeMs = System.currentTimeMillis();
        if (leg.routeId == null || leg.routeId.isEmpty() || leg.toId == null || leg.toId.isEmpty() || leg.staOrder <= 0) {
            return null;
        }
        try {
            if ("SEOUL".equals(leg.routeSource)) {
                BusApi.SeoulArrival a = BusApi.getSeoulArrival(key, leg.toId, leg.routeId, leg.staOrder);
                if (a == null) {
                    r.text = "실시간: 도착 예정 버스 없음 · GPS 기준";
                    return r;
                }
                r.busLive = true;
                int threshold = prefs.getTransferThreshold();
                if (a.isArrive1 == 1) r.busLocationNo = 0;
                else if (a.traTime1 >= 0 && a.traTime1 <= threshold * 2) r.busLocationNo = threshold;
                else r.busLocationNo = 99;
                r.text = "실시간 " + a.arrmsg1 + (a.stationNm1.isEmpty() ? "" : " · 현재 " + a.stationNm1 + " 부근");
            } else {
                BusApi.BusArrival a = BusApi.getGbisArrivalItem(key, leg.toId, leg.routeId, leg.staOrder);
                if (a == null) {
                    r.text = "실시간: 도착 예정 버스 없음 · GPS 기준";
                    return r;
                }
                r.busLive = true;
                r.busLocationNo = a.locationNo1;
                StringBuilder sb = new StringBuilder("실시간 ");
                sb.append(a.routeName);
                if (a.predictTime1 >= 0) sb.append(" · ").append(a.predictTime1).append("분 후");
                else if (a.predictTimeSec1 >= 0) sb.append(" · ").append(a.predictTimeSec1 / 60).append("분 후");
                if (a.locationNo1 >= 0) sb.append(" · ").append(a.locationNo1).append("정류장 전");
                if (!a.stationNm1.isEmpty()) sb.append(" (").append(a.stationNm1).append(")");
                if ("STOP".equals(a.flag)) sb.append(" · 운행종료");
                r.text = sb.toString();
            }
        } catch (Exception e) {
            r.text = "실시간 연결 실패 · GPS 기준 (" + shortMsg(e) + ")";
        }
        return r;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tickRunnable);
        clearArrivalState();
        stopLocationUpdates();
        try {
            player.release();
        } catch (Exception ignored) {
        }
        AlarmState.running = false;
        AlarmState.alarming = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
