package com.mincheol.metrobusalarm.core;

/**
 * 구간별 알림 발화 잠금 상태 (순수 자바 · JVM 유닛 테스트 가능).
 *
 * - 한 구간(leg)에서는 사전 알림(pre_arrival)이 딱 1번만 발화한다: markFired()는 성공 시 true,
 *   이미 발화했거나 알람 중이면 false.
 * - '알람 끄기'(dismiss)는 알람 표시만 끄고, 같은 구간에서 다시 발화하지 않는다(fired 유지).
 * - '다음 구간 시작'(nextLeg)에서만 새 구간에 대해 다시 발화할 수 있다.
 *
 * v2.7: 도착역 도착 알림(arrival) 잠금을 사전 알림과 분리했다.
 * - 도착 알림은 사전 알림이 발화(fired)된 뒤에만 1회 발화할 수 있고(canFireArrival / markArrivalFired),
 *   따로 dismissArrival() 할 수 있다. 사전 알림이 아직 울리는 중이어도 도착하면 도착 알림으로 전환된다.
 * - nextLeg() / jumpTo() / reset() 은 두 잠금을 모두 초기화한다.
 */
public class AlarmGate {
    private int legIndex = 0;
    // ---- 사전 알림(pre-arrival) ----
    private boolean fired = false;
    private boolean alarming = false;
    // ---- 도착역 도착 알림(arrival) — v2.7 ----
    private boolean arrivalFired = false;
    private boolean arrivalAlarming = false;

    /** 새 경로 시작: 0번 구간, 발화 가능 상태로 초기화. */
    public void reset() {
        legIndex = 0;
        fired = false;
        alarming = false;
        arrivalFired = false;
        arrivalAlarming = false;
    }

    public int legIndex() {
        return legIndex;
    }

    /** 사전 알림이 울리는 중인지. */
    public boolean isAlarming() {
        return alarming;
    }

    /** 이 구간에서 이미 사전 알림이 발화했는지 (알람을 꺼도 true 유지 → 재발화 방지). */
    public boolean isFired() {
        return fired;
    }

    /** 사전 알림 발화 가능 여부. */
    public boolean canFire() {
        return !fired && !alarming;
    }

    /** 사전 알림 발화 시도. 같은 구간에서 두 번째 이후 호출은 false를 돌려주고 아무 것도 바꾸지 않는다. */
    public boolean markFired() {
        if (!canFire()) return false;
        fired = true;
        alarming = true;
        return true;
    }

    /** 사전 알림 끄기: 알람 중 상태만 해제. fired는 유지되어 같은 구간에서 다시 울리지 않는다. */
    public void dismiss() {
        alarming = false;
    }

    // ---------------- v2.7: 도착역 도착 알림 ----------------

    /** 이 구간에서 도착 알림이 이미 발화했는지. */
    public boolean isArrivalFired() {
        return arrivalFired;
    }

    /** 도착 알림이 울리는 중인지. */
    public boolean isArrivalAlarming() {
        return arrivalAlarming;
    }

    /** 둘 중 아무 알림이나 울리는 중인지. */
    public boolean isAnyAlarming() {
        return alarming || arrivalAlarming;
    }

    /**
     * 도착 알림 발화 가능 여부: 사전 알림이 이미 발화했고, 이 구간의 도착 알림은 아직 안 울렸어야 한다.
     * (사전 알림 → 도착 알림 순서 보장 · 출발역에서 사전 알림 없이 도착 알림이 먼저 울리는 것을 막는다)
     */
    public boolean canFireArrival() {
        return fired && !arrivalFired && !arrivalAlarming;
    }

    /** 도착 알림 발화 시도. 성공 시 사전 알림 표시 상태는 내려가고 도착 알림이 울리는 상태가 된다. */
    public boolean markArrivalFired() {
        if (!canFireArrival()) return false;
        arrivalFired = true;
        arrivalAlarming = true;
        alarming = false;
        return true;
    }

    /** 도착 알림 끄기: 알람 중 상태만 해제. arrivalFired 는 유지되어 같은 구간에서 다시 울리지 않는다. */
    public void dismissArrival() {
        arrivalAlarming = false;
    }

    /** 다음 구간으로 이동: 새 구간에 대해 사전 알림·도착 알림 모두 다시 1회 발화할 수 있다. */
    public void nextLeg() {
        legIndex++;
        fired = false;
        alarming = false;
        arrivalFired = false;
        arrivalAlarming = false;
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
        arrivalFired = false;
        arrivalAlarming = false;
    }
}
