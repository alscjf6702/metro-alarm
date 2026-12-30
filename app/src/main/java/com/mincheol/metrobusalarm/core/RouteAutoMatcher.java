package com.mincheol.metrobusalarm.core;

import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import java.util.List;

/**
 * v2.2: 현재 GPS 위치로 경로(구간)와 역/정류장을 자동 매칭하는 순수 자바 로직 (JVM 유닛 테스트 가능).
 *
 * - 경로의 모든 구간(leg)의 모든 역(또는 버스 정류장) 좌표를 현재 위치와 비교해
 *   임계 거리(기본 1.5km) 안에서 가장 가까운 역을 찾는다.
 * - 이미 1구간 환승역을 지나 2구간 중간 역(예: 영등포·안양)에 있으면 1구간을 건너뛰고
 *   해당 구간(legIndex=1)의 현재 역부터 바로 추적한다 (뒷북 알림 방지).
 * - 환승역처럼 두 구간에 같은 좌표가 있으면(동률) 뒤쪽(진행 방향) 구간을 선택한다.
 * - Tracker는 주행 중 GPS 튐을 막기 위해
 *     · 같은 구간에서는 역 인덱스가 뒤로 가지 않게(단조 증가) 하고,
 *     · 앞 구간/다음 구간으로의 전환은 연속 CONFIRM_COUNT회 관측돼야 확정하며,
 *     · 지나온 앞 구간으로 되돌아가지 않는다. (최초 매칭은 1회 관측으로 즉시 반영)
 */
public final class RouteAutoMatcher {
    /** GPS 위치에서 역까지 이 거리 안이면 그 역에 있는 것으로 본다. */
    public static final double MAX_MATCH_METERS = 1500.0;
    /** 구간 전환 확정에 필요한 연속 관측 횟수 (일시적 GPS 튐 방지). */
    public static final int CONFIRM_COUNT = 2;

    private RouteAutoMatcher() {
    }

    public static class Match {
        public int legIndex = -1;
        public int stopIndex = -1;
        public double distanceMeters = -1.0;
        public String stationName = "";
        public String lineLabel = "";

        public boolean valid() {
            return legIndex >= 0 && stopIndex >= 0;
        }
    }

    public static double distanceMeters(RouteLeg leg, int stopIndex, double lat, double lng) {
        if (leg == null || leg.stops == null || stopIndex < 0 || stopIndex >= leg.stops.size()) {
            return Double.MAX_VALUE;
        }
        StopPoint s = leg.stops.get(stopIndex);
        if (s.lat == 0.0 && s.lng == 0.0) return Double.MAX_VALUE;
        return SubwayRepository.haversineMeters(lat, lng, s.lat, s.lng);
    }

    /**
     * 경로 전체에서 현재 위치와 가장 가까운 역/정류장을 찾는다.
     * 거리가 같으면(환승역처럼 두 구간이 같은 좌표를 공유) 뒤쪽 구간(legIndex가 큰 쪽)을 우선한다.
     */
    public static Match nearest(List<RouteLeg> legs, double lat, double lng, double maxMeters) {
        Match best = new Match();
        if (legs == null || (lat == 0.0 && lng == 0.0)) return best;
        double bestD = maxMeters;
        for (int li = 0; li < legs.size(); li++) {
            RouteLeg leg = legs.get(li);
            if (leg == null || leg.stops == null) continue;
            for (int si = 0; si < leg.stops.size(); si++) {
                double d = distanceMeters(leg, si, lat, lng);
                if (d == Double.MAX_VALUE) continue;
                boolean closer = d < bestD - 0.5;
                boolean tieLater = best.valid() && Math.abs(d - bestD) <= 0.5 && li > best.legIndex;
                if (closer || tieLater) {
                    bestD = d;
                    best.legIndex = li;
                    best.stopIndex = si;
                    best.distanceMeters = d;
                    best.stationName = leg.stops.get(si).name;
                    best.lineLabel = leg.lineLabel();
                }
            }
        }
        return best;
    }

    /** 기본 임계 거리(1.5km) 안에서 가장 가까운 역. */
    public static Match nearest(List<RouteLeg> legs, double lat, double lng) {
        return nearest(legs, lat, lng, MAX_MATCH_METERS);
    }

    /** 주행 중 상태 추적기(GPS 튐 방지 · 자동 구간 전환). */
    public static class Tracker {
        private int legIndex = -1;
        private int stopIndex = -1;
        private int pendingLeg = -1;
        private int pendingCount = 0;

        public int legIndex() {
            return legIndex;
        }

        public int stopIndex() {
            return stopIndex;
        }

        public boolean active() {
            return legIndex >= 0;
        }

        public void reset() {
            legIndex = -1;
            stopIndex = -1;
            pendingLeg = -1;
            pendingCount = 0;
        }

        /** 수동 구간 전환('다음 구간 시작') 등 외부에서 확정된 구간으로 추적 상태를 맞춘다. */
        public void forceLeg(int leg, int stop) {
            this.legIndex = leg;
            this.stopIndex = Math.max(0, stop);
            this.pendingLeg = -1;
            this.pendingCount = 0;
        }

        public Match update(List<RouteLeg> legs, double lat, double lng) {
            return update(legs, lat, lng, MAX_MATCH_METERS, CONFIRM_COUNT);
        }

        public Match update(List<RouteLeg> legs, double lat, double lng, double maxMeters, int confirmCount) {
            Match cand = nearest(legs, lat, lng, maxMeters);
            if (!cand.valid()) {
                pendingLeg = -1;
                pendingCount = 0;
                return current(legs);
            }
            if (legIndex < 0) {
                // 최초 매칭은 1회 관측으로 즉시 반영
                legIndex = cand.legIndex;
                stopIndex = cand.stopIndex;
                pendingLeg = -1;
                pendingCount = 0;
                return current(legs);
            }
            if (cand.legIndex == legIndex) {
                // 같은 구간: 진행 방향으로만 인덱스 증가 (GPS 지터로 뒤로 가지 않음)
                if (cand.stopIndex > stopIndex) stopIndex = cand.stopIndex;
                pendingLeg = -1;
                pendingCount = 0;
                return current(legs);
            }
            if (cand.legIndex > legIndex) {
                // 다음(또는 건너뛸) 구간: 연속 확인 후 전환
                if (pendingLeg == cand.legIndex) {
                    pendingCount++;
                } else {
                    pendingLeg = cand.legIndex;
                    pendingCount = 1;
                }
                if (pendingCount >= Math.max(1, confirmCount)) {
                    legIndex = cand.legIndex;
                    stopIndex = cand.stopIndex;
                    pendingLeg = -1;
                    pendingCount = 0;
                }
                return current(legs);
            }
            // cand.legIndex < legIndex: 이미 지나온 구간 → 무시
            return current(legs);
        }

        private Match current(List<RouteLeg> legs) {
            Match m = new Match();
            if (!active() || legs == null || legIndex >= legs.size()) return m;
            RouteLeg leg = legs.get(legIndex);
            if (leg == null || leg.stops == null || stopIndex < 0 || stopIndex >= leg.stops.size()) return m;
            m.legIndex = legIndex;
            m.stopIndex = stopIndex;
            m.stationName = leg.stops.get(stopIndex).name;
            m.lineLabel = leg.lineLabel();
            m.distanceMeters = -1.0;
            return m;
        }
    }

    // ---------- 안내 문구 ----------

    public static String stationLabel(String name, boolean bus) {
        if (name == null) return "";
        if (bus) return name;
        return name.endsWith("역") ? name : name + "역";
    }

    /** 예: "1호선 영등포역 → 병점역 (남은 12역)" / 버스는 "1000번 버스 병점역후문 → 병점역 (남은 3정류장)" */
    public static String currentLocationLabel(RouteLeg leg, int stopIndex) {
        if (leg == null || leg.stops == null || stopIndex < 0 || stopIndex >= leg.stops.size()) return "";
        String from = stationLabel(leg.stops.get(stopIndex).name, leg.isBus());
        String to = stationLabel(leg.toName, leg.isBus());
        int remaining = Math.max(0, leg.stops.size() - 1 - stopIndex);
        return leg.lineLabel() + " " + from + " → " + to
                + " (남은 " + remaining + (leg.isBus() ? "정류장)" : "역)");
    }

    /** 상단 배너·내 열차 화면용: "현재 위치 반영: 1호선 영등포역 → 병점역 (남은 12역)" */
    public static String reflectBanner(RouteLeg leg, int stopIndex) {
        String loc = currentLocationLabel(leg, stopIndex);
        return loc.isEmpty() ? "" : "현재 위치 반영: " + loc;
    }
}
