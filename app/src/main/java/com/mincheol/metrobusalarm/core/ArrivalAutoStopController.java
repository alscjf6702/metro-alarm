package com.mincheol.metrobusalarm.core;

import com.mincheol.metrobusalarm.data.SubwayRepository;

/**
 * v2.7: "도착역 도착 후 10초간 움직임이 없으면 자동 종료" 상태머신 (순수 자바 · JVM 유닛 테스트 가능).
 *
 *  - {@link #arm(long, boolean, double, double)}: 최종 도착역 하차 알림이 발화된 순간부터 카운트다운 시작
 *    (arrivalMs = lastActivityMs = now).
 *  - 움직임이 감지되면 마지막 움직임 시각(lastActivityMs)이 now 로 갱신되어 10초 타이머가 다시 시작된다:
 *      1) 가속도 센서: TYPE_LINEAR_ACCELERATION(m/s², 임계 1.2) 또는
 *         TYPE_ACCELEROMETER(직전 샘플과의 차이/델타, 임계 2.0)
 *      2) GPS 위치가 의미 있게 이동: 기준점(anchor)에서 max(15m, 정확도) 이상 (정확도 60m 초과 픽스는 무시)
 *      3) 사용자의 명시적 조작(알림 '＋10초 연장' 버튼 등)
 *  - 마지막 움직임(또는 도착 알림 발화) 이후 {@link #QUIET_TIMEOUT_MS}(10초) 동안 움직임이 없으면
 *    {@link StopReason#QUIET_TIMEOUT}.
 *  - 안전 상한: 미세한 움직임이 계속 이어져도 도착 알림 후 {@link #MAX_WAIT_MS}(3분)이 지나면
 *    {@link StopReason#MAX_WAIT}, 도착역 좌표에서 {@link #STATION_AWAY_METERS}(400m) 이상 멀어지면
 *    즉시 {@link StopReason#MOVED_AWAY}.
 *  - 센서가 없는 기기에서는 onMotion 호출 없이도 GPS·타이머만으로 동작한다.
 */
public class ArrivalAutoStopController {

    /** 도착 알림 발화(또는 마지막 움직임) 후 이 시간 동안 움직임이 없으면 자동 종료. */
    public static final long QUIET_TIMEOUT_MS = 10_000L;
    /** 안전 상한: 계속 움직임이 있어도 도착 알림 후 이 시간이 지나면 자동 종료. */
    public static final long MAX_WAIT_MS = 180_000L;
    /** GPS 기준 "의미 있는 이동" 최소 거리(m). */
    public static final double GPS_MOVE_METERS = 15.0;
    /** 도착역에서 이 거리(m) 이상 멀어지면 즉시 종료. */
    public static final double STATION_AWAY_METERS = 400.0;
    /** TYPE_LINEAR_ACCELERATION 크기 임계값 (m/s²). */
    public static final float MOTION_LINEAR_THRESHOLD = 1.2f;
    /** TYPE_ACCELEROMETER 직전 샘플과의 차이(고역 통과 델타) 임계값 (m/s²). */
    public static final float MOTION_ACCEL_DELTA_THRESHOLD = 2.0f;
    /** 정확도가 이보다 나쁜 GPS 픽스는 이동 판정에서 무시한다. */
    public static final double MAX_GPS_ACCURACY_METERS = 60.0;

    public enum StopReason {
        NONE,
        /** 10초간 움직임이 없어 자동 종료 */
        QUIET_TIMEOUT,
        /** 안전 상한(3분) 도달 */
        MAX_WAIT,
        /** 도착역에서 400m 이상 멀어짐 */
        MOVED_AWAY,
        /** 사용자가 직접 종료 */
        USER
    }

    private boolean armed = false;
    private boolean hasStation = false;
    private double stationLat = 0.0;
    private double stationLng = 0.0;
    private long arrivalMs = 0L;
    private long lastActivityMs = 0L;
    private boolean hasAnchor = false;
    private double anchorLat = 0.0;
    private double anchorLng = 0.0;
    private StopReason reason = StopReason.NONE;
    private int activityResets = 0;

    /**
     * 도착 알림 발화 시점에 타이머를 가동한다.
     *
     * @param nowMs          현재 시각(ms)
     * @param hasStationPos  도착역 좌표를 아는지 (모르면 멀어짐 판정은 건너뛴다)
     * @param stationLat     도착역 위도
     * @param stationLng     도착역 경도
     */
    public void arm(long nowMs, boolean hasStationPos, double stationLat, double stationLng) {
        armed = true;
        hasStation = hasStationPos && (stationLat != 0.0 || stationLng != 0.0);
        this.stationLat = stationLat;
        this.stationLng = stationLng;
        arrivalMs = nowMs;
        lastActivityMs = nowMs;
        hasAnchor = false;
        anchorLat = 0.0;
        anchorLng = 0.0;
        reason = StopReason.NONE;
        activityResets = 0;
    }

    /** 감시 종료·구간 전환 등으로 상태머신을 초기화한다. */
    public void reset() {
        armed = false;
        hasStation = false;
        stationLat = 0.0;
        stationLng = 0.0;
        arrivalMs = 0L;
        lastActivityMs = 0L;
        hasAnchor = false;
        anchorLat = 0.0;
        anchorLng = 0.0;
        reason = StopReason.NONE;
        activityResets = 0;
    }

    public boolean isArmed() {
        return armed;
    }

    /** 자동 종료 사유가 결정되었는지. */
    public boolean shouldStop() {
        return reason != StopReason.NONE;
    }

    public StopReason stopReason() {
        return reason;
    }

    public long arrivalMs() {
        return arrivalMs;
    }

    public long lastActivityMs() {
        return lastActivityMs;
    }

    /** 움직임으로 타이머가 리셋된 횟수 (테스트·디버그용). */
    public int activityResets() {
        return activityResets;
    }

    /** 10초 무동작 타이머의 남은 시간(ms). */
    public long quietRemainingMs(long nowMs) {
        if (!armed) return 0L;
        long elapsed = Math.max(0L, nowMs - lastActivityMs);
        return Math.max(0L, QUIET_TIMEOUT_MS - elapsed);
    }

    /** 카운트다운 표시용 남은 초 (0~10). */
    public int remainingSeconds(long nowMs) {
        if (!armed) return 0;
        long rem = quietRemainingMs(nowMs);
        return (int) Math.ceil(rem / 1000.0);
    }

    /** 안전 상한(3분)까지 남은 시간(ms). */
    public long maxWaitRemainingMs(long nowMs) {
        if (!armed) return 0L;
        long elapsed = Math.max(0L, nowMs - arrivalMs);
        return Math.max(0L, MAX_WAIT_MS - elapsed);
    }

    /**
     * 가속도 센서 움직임 입력.
     *
     * @param nowMs     이벤트 시각(ms)
     * @param magnitude 선형 가속도 크기(linear=true) 또는 가속도계 샘플 델타 크기(linear=false), m/s²
     * @param linear    TYPE_LINEAR_ACCELERATION 이면 true, TYPE_ACCELEROMETER 델타면 false
     * @return 타이머가 리셋되었으면 true
     */
    public boolean onMotion(long nowMs, float magnitude, boolean linear) {
        if (!armed || shouldStop()) return false;
        float threshold = linear ? MOTION_LINEAR_THRESHOLD : MOTION_ACCEL_DELTA_THRESHOLD;
        if (magnitude >= threshold) {
            touch(nowMs);
            return true;
        }
        return false;
    }

    /** 사용자가 직접 조작(알림 '연장' 버튼 등) → 10초 타이머 리셋. */
    public boolean onUserInteraction(long nowMs) {
        if (!armed || shouldStop()) return false;
        touch(nowMs);
        return true;
    }

    /**
     * GPS 위치 입력.
     * - 도착역에서 400m 이상 멀어지면 즉시 MOVED_AWAY 로 종료.
     * - 기준점(anchor)에서 max(15m, 정확도) 이상 이동하면 타이머를 리셋하고 기준점을 옮긴다.
     *
     * @return 타이머가 리셋되었거나 종료 사유가 결정되었으면 true
     */
    public boolean onLocation(long nowMs, double lat, double lng, double accuracyMeters) {
        if (!armed || shouldStop()) return false;
        if (lat == 0.0 && lng == 0.0) return false;
        if (accuracyMeters > MAX_GPS_ACCURACY_METERS) return false; // 정확도 나쁜 픽스는 무시
        if (hasStation) {
            double fromStation = SubwayRepository.haversineMeters(lat, lng, stationLat, stationLng);
            if (fromStation > STATION_AWAY_METERS) {
                reason = StopReason.MOVED_AWAY;
                return true;
            }
        }
        double threshold = Math.max(GPS_MOVE_METERS, accuracyMeters > 0 ? accuracyMeters : 0.0);
        if (!hasAnchor) {
            hasAnchor = true;
            anchorLat = lat;
            anchorLng = lng;
            return false;
        }
        double moved = SubwayRepository.haversineMeters(anchorLat, anchorLng, lat, lng);
        if (moved >= threshold) {
            anchorLat = lat;
            anchorLng = lng;
            touch(nowMs);
            return true;
        }
        return false;
    }

    /**
     * 현재 시각 기준으로 자동 종료 여부를 판정한다 (도착 알림 후 매 틱 호출).
     * 종료 사유가 결정되면 한 번 결정된 뒤에는 유지된다(latched).
     */
    public StopReason evaluateStop(long nowMs) {
        if (!armed || shouldStop()) return reason;
        if (nowMs - arrivalMs >= MAX_WAIT_MS) {
            reason = StopReason.MAX_WAIT;
        } else if (nowMs - lastActivityMs >= QUIET_TIMEOUT_MS) {
            reason = StopReason.QUIET_TIMEOUT;
        }
        return reason;
    }

    /** 사용자가 직접 종료(알림 끄기·종료 버튼)했을 때 기록. */
    public void stopByUser() {
        if (armed) reason = StopReason.USER;
    }

    private void touch(long nowMs) {
        lastActivityMs = nowMs;
        activityResets++;
    }
}
