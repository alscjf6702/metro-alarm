package com.mincheol.metrobusalarm.core;

/**
 * 구간별 알림 발화 잠금 상태 (순수 자바 · JVM 유닛 테스트 가능).
 *
 * - 한 구간(leg)에서는 알림이 딱 1번만 발화한다: markFired()는 성공 시 true, 이미 발화했거나
 *   알람 중이면 false.
 * - '알람 끄기'(dismiss)는 알람 표시만 끄고, 같은 구간에서 다시 발화하지 않는다(fired 유지).
 * - '다음 구간 시작'(nextLeg)에서만 새 구간에 대해 다시 발화할 수 있다.
 */
public class AlarmGate {
    private int legIndex = 0;
    private boolean fired = false;
    private boolean alarming = false;

    /** 새 경로 시작: 0번 구간, 발화 가능 상태로 초기화. */
    public void reset() {
        legIndex = 0;
        fired = false;
        alarming = false;
    }

    public int legIndex() {
        return legIndex;
    }

    public boolean isAlarming() {
        return alarming;
    }

    /** 이 구간에서 이미 발화했는지 (알람을 꺼도 true 유지 → 재발화 방지). */
    public boolean isFired() {
        return fired;
    }

    public boolean canFire() {
        return !fired && !alarming;
    }

    /** 발화 시도. 같은 구간에서 두 번째 이후 호출은 false를 돌려주고 아무 것도 바꾸지 않는다. */
    public boolean markFired() {
        if (!canFire()) return false;
        fired = true;
        alarming = true;
        return true;
    }

    /** 알람 끄기: 알람 중 상태만 해제. fired는 유지되어 같은 구간에서 다시 울리지 않는다. */
    public void dismiss() {
        alarming = false;
    }

    /** 다음 구간으로 이동: 새 구간에 대해 다시 1회 발화할 수 있다. */
    public void nextLeg() {
        legIndex++;
        fired = false;
        alarming = false;
    }

    /**
     * v2.2: GPS 자동 매칭으로 이미 지나온 구간을 건너뛰어 특정 구간으로 바로 이동한다.
     * 새 구간에 대해 다시 1회 발화할 수 있다 (뒷북 알림 방지).
     */
    public void jumpTo(int newLegIndex) {
        if (newLegIndex <= legIndex) return;
        legIndex = newLegIndex;
        fired = false;
        alarming = false;
    }
}
