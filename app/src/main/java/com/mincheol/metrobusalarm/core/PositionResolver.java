package com.mincheol.metrobusalarm.core;

/**
 * v2.3: GPS 자동 매칭 역(tracker)과 실시간 열차 위치 API(realtimePosition)가 서로 다른 역을 가리킬 때
 * (예: GPS 자동 매칭 '명학역' vs 실시간 0680 열차 '군포역 도착') 하나의 기준 역으로 통일한다.
 *
 * - 실시간 열차 위치가 확인되면 실제 열차가 더 진행된 역에 있으므로, 둘 중 더 진행된 쪽(구간 내 인덱스가 큰 쪽)을
 *   기준으로 삼는다. (예: 명학역 index 12 vs 군포역 index 14 → 군포역 기준)
 * - 인덱스가 같으면 실시간 위치를 우선한다(도착/출발 같은 실제 열차 상태 반영).
 * - 이 기준 인덱스 하나로 '현재 위치 반영' 문구 · ETA/남은 정거장 · 노선도 현재 역이 모두 계산되므로
 *   화면의 숫자와 문구가 100% 일치한다.
 */
public final class PositionResolver {

    public static class Basis {
        /** 기준 역이 정해졌는지 */
        public boolean valid = false;
        /** 현재 구간 stops 기준 인덱스 */
        public int stopIndex = -1;
        /** 실시간 열차 위치를 기준으로 삼았는지 (false면 GPS 자동 매칭 기준) */
        public boolean fromLive = false;
    }

    private PositionResolver() {
    }

    /**
     * @param gpsMatched     GPS 자동 매칭이 현재 구간에서 유효한지
     * @param gpsStopIndex   GPS 자동 매칭 역 인덱스
     * @param liveFresh      실시간 열차 위치가 신선한지
     * @param liveStopIndex  실시간 열차 위치의 역 인덱스 (없으면 -1)
     * @param stopCount      현재 구간의 전체 stops 수
     */
    public static Basis resolve(boolean gpsMatched, int gpsStopIndex,
                                boolean liveFresh, int liveStopIndex, int stopCount) {
        Basis b = new Basis();
        if (stopCount <= 0) return b;
        int last = stopCount - 1;
        boolean hasGps = gpsMatched && gpsStopIndex >= 0;
        boolean hasLive = liveFresh && liveStopIndex >= 0;
        int g = hasGps ? Math.max(0, Math.min(last, gpsStopIndex)) : -1;
        int l = hasLive ? Math.max(0, Math.min(last, liveStopIndex)) : -1;

        if (l >= 0 && (g < 0 || l >= g)) {
            b.valid = true;
            b.stopIndex = l;
            b.fromLive = true;
        } else if (g >= 0) {
            b.valid = true;
            b.stopIndex = g;
            b.fromLive = false;
        }
        return b;
    }
}
