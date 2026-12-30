package com.mincheol.metrobusalarm.core;

/**
 * v2.3: 노선도가 '내 열차'로 포커스할 때 한눈에 보여 줄 역 범위(약 5~8개 역)를 계산한다.
 * 현재 역을 포함해 최대 8개 역(가능하면 앞 3개 · 뒤 4개)이 들어오도록 구간 인덱스를 잡는다.
 */
public final class MapFocusWindow {
    public static final int MAX_STATIONS = 8;
    public static final int MIN_STATIONS = 5;
    public static final int BEFORE = 3;

    private MapFocusWindow() {
    }

    /** @return [from, to] 포함 범위 (stopCount<=0이면 {0,-1}) */
    public static int[] range(int centerIndex, int stopCount) {
        if (stopCount <= 0) return new int[]{0, -1};
        int count = Math.min(stopCount, MAX_STATIONS);
        int center = Math.max(0, Math.min(stopCount - 1, centerIndex));
        int from = center - BEFORE;
        from = Math.max(0, Math.min(stopCount - count, from));
        return new int[]{from, from + count - 1};
    }

    public static int count(int centerIndex, int stopCount) {
        int[] r = range(centerIndex, stopCount);
        return r[1] - r[0] + 1;
    }
}
