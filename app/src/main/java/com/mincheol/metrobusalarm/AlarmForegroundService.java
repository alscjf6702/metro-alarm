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
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.mincheol.metrobusalarm.core.AlarmGate;
import com.mincheol.metrobusalarm.core.AlarmLogic;
import com.mincheol.metrobusalarm.core.AlarmState;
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
    public static final String EXTRA_PLAN = "extra_plan_json";

    private static final String CH_MONITOR = "metro_monitor";
    private static final String CH_ALARM = "metro_alarm";
    private static final int NOTIF_MONITOR = 1001;
    private static final int NOTIF_ALARM = 1002;
    private static final long TICK_MS = 2000L;
    private static final long LIVE_POLL_MS = 15000L;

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
            if (match.valid() && match.legIndex > gate.legIndex() && !gate.isAlarming()) {
                gate.jumpTo(match.legIndex);
                legStartMs = now;
                live = null;
                lastLivePollMs = 0L;
                livePolling = false;
                lastNotifText = "";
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
        if (!gate.isAlarming() && now - lastLivePollMs > LIVE_POLL_MS && !livePolling) {
            startLivePoll(leg, prog, legIdx);
        }

        if (gate.isAlarming()) {
            // 자동 전환 옵션: 환승역 도착이 확인되면 다음 구간으로 넘어간다
            if (prefs.isAutoNextLeg() && !lastLeg) {
                boolean arrived = false;
                if (hasFix && leg.toLat != 0.0) {
                    arrived = SubwayRepository.haversineMeters(lat, lng, leg.toLat, leg.toLng) <= radius * 1.2;
                }
                if (!arrived && prog != null && prog.valid && prog.index >= leg.alightIndex() - 0.05) {
                    arrived = true;
                }
                if (arrived) {
                    goNextLeg(true);
                    return;
                }
            }
            AlarmState.status = statusLine;
            return;
        }
        if (gate.isFired()) {
            statusLine = "🔕 알람이 꺼졌습니다. " + (lastLeg ? "'종료'를 누르면 감시를 끝냅니다." : "'다음 구간 시작'을 누르면 다음 구간을 감시합니다.");
            updateMonitorNotification(statusLine);
            AlarmState.status = statusLine;
            return;
        }

        boolean trigger = false;
        String currentText = "";
        String targetText = "";
        double displayIdx = -1.0;
        int alight = leg.alightIndex();
        final long legElapsedMs = legStartMs > 0 ? Math.max(0L, now - legStartMs) : 0L;
        final double distToAlight = (hasFix && !leg.stops.isEmpty())
                ? SubwayRepository.haversineMeters(lat, lng,
                        leg.stops.get(Math.min(alight, leg.stops.size() - 1)).lat,
                        leg.stops.get(Math.min(alight, leg.stops.size() - 1)).lng)
                : -1.0;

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

    private void dismissAlarm() {
        player.stop();
        gate.dismiss();
        if (nm != null) nm.cancel(NOTIF_ALARM);
        if (plan == null) {
            stopEverything();
            return;
        }
        if (gate.legIndex() >= plan.legs.size() - 1) {
            stopEverything();
            return;
        }
        // 환승 알림만 끈 상태 → '다음 구간 시작'을 기다리며 감시 유지
        statusLine = "🔕 알람이 꺼졌습니다. '다음 구간 시작'을 누르면 다음 구간을 감시합니다.";
        updateMonitorNotification(statusLine);
        AlarmState.status = statusLine;
        AlarmState.alarming = false;
    }

    private void goNextLeg(boolean auto) {
        player.stop();
        gate.dismiss();
        if (nm != null) nm.cancel(NOTIF_ALARM);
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
