package com.mincheol.metrobusalarm.core;

/**
 * 알림 진동 정책 (순수 자바 · JVM 유닛 테스트 가능).
 *
 * v2.0 버그: 기본 설정이 "반복 진동" ON 이고 VibrationEffect.createWaveform(pattern, 0)으로
 * 무한 반복(repeat index 0)을 걸어서, 사용자가 '알람 끄기'를 누르지 않으면 진동이 영원히 계속됐다.
 * v2.1: 기본은 짧은 1회 패턴(repeat = -1). 사용자가 설정에서 반복을 켜더라도 최대 2회까지만 울리고
 * 자동으로 멈춘다.
 */
public final class VibrationPolicy {
    private VibrationPolicy() {
    }

    /** 짧고 분명한 3회 펄스 패턴: [대기, 진동, 쉼, 진동, 쉼, 진동] (단위 ms). */
    public static final long[] PATTERN_MS = new long[]{0L, 260L, 160L, 260L, 160L, 480L};

    /** 반복을 켠 경우에도 자동 정지까지 최대 이 횟수만 재생한다. */
    public static final int MAX_REPEAT_CYCLES = 2;

    /** 반복 옵션이 꺼져 있으면 -1(1회만), 켜져 있으면 0(웨이브폼 처음부터 반복)이되 아래 자동 정지와 함께 쓴다. */
    public static int repeatIndex(boolean repeatEnabled) {
        return repeatEnabled ? 0 : -1;
    }

    /** 패턴 1회 재생에 걸리는 시간(ms). */
    public static long singleCycleMs() {
        long sum = 0L;
        for (long v : PATTERN_MS) sum += Math.max(0L, v);
        return sum;
    }

    /** 실제로 진동이 울리는 총 횟수(사이클). 기본 1회, 반복 켜도 최대 2회. */
    public static int cycles(boolean repeatEnabled) {
        return repeatEnabled ? MAX_REPEAT_CYCLES : 1;
    }

    /** 반복을 켠 경우 자동으로 취소할 시점(ms). 반복이 꺼져 있으면 -1(자동 취소 불필요). */
    public static long autoCancelAfterMs(boolean repeatEnabled) {
        if (!repeatEnabled) return -1L;
        return singleCycleMs() * MAX_REPEAT_CYCLES + 50L;
    }
}
