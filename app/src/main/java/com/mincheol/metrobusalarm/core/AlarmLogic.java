package com.mincheol.metrobusalarm.core;

import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import java.util.ArrayList;
import java.util.List;

/**
 * 순수 자바 알림 판단 로직 (JVM 유닛 테스트 가능).
 * - GPS 진행률(노선 폴리라인 투영) · 지오펜스 · 급행 정차역 수 · 안내 문구 생성.
 */
public class AlarmLogic {
    public static class Progress {
        public double index = 0.0;       // 출발(0) ~ 도착(stops.size()-1) 투영 위치
        public double nearestDistance = 99999.0;
        public int nearestIndex = 0;
        public boolean valid = false;
    }

    /** 현재 GPS 위치를 노선(정류장 좌표 연결선) 위에 투영해 진행 인덱스를 계산한다. */
    public static Progress routeProgress(List<StopPoint> stops, double lat, double lng) {
        Progress p = new Progress();
        if (stops == null || stops.isEmpty()) return p;
        if (lat == 0.0 && lng == 0.0) return p;
        p.valid = true;

        // 가장 가까운 정류장
        for (int i = 0; i < stops.size(); i++) {
            double d = SubwayRepository.haversineMeters(lat, lng, stops.get(i).lat, stops.get(i).lng);
            if (d < p.nearestDistance) {
                p.nearestDistance = d;
                p.nearestIndex = i;
            }
        }
        if (stops.size() == 1) {
            p.index = 0.0;
            return p;
        }

        double bestDist = Double.MAX_VALUE;
        double bestIndex = 0.0;
        double cosLat = Math.cos(Math.toRadians(lat));
        for (int i = 0; i < stops.size() - 1; i++) {
            StopPoint a = stops.get(i);
            StopPoint b = stops.get(i + 1);
            double ax = (a.lng - lng) * 111320.0 * cosLat;
            double ay = (a.lat - lat) * 110540.0;
            double bx = (b.lng - lng) * 111320.0 * cosLat;
            double by = (b.lat - lat) * 110540.0;
            double dx = bx - ax, dy = by - ay;
            double len2 = dx * dx + dy * dy;
            double t = 0.0;
            if (len2 > 1e-6) {
                t = -(ax * dx + ay * dy) / len2; // 원점(현재 위치)에서 선분 위 투영
                t = Math.max(0.0, Math.min(1.0, t));
            }
            double px = ax + t * dx;
            double py = ay + t * dy;
            double d = Math.sqrt(px * px + py * py);
            if (d < bestDist - 1e-6) {
                bestDist = d;
                bestIndex = i + t;
            }
        }
        p.index = bestIndex;
        return p;
    }

    public static int effectiveThreshold(int threshold, int alightIndex) {
        int maxEff = Math.max(1, alightIndex);
        return Math.max(1, Math.min(threshold, maxEff));
    }

    /** N역 전 기준이 되는 정류장 인덱스 (alightIndex - 유효 임계값). */
    public static int triggerStopIndex(int alightIndex, int threshold) {
        return Math.max(0, alightIndex - effectiveThreshold(threshold, alightIndex));
    }

    /**
     * v2.1: 출발역이 알림 기준 정류장(triggerStopIndex == 0)이 되는 1~2역 구간에서,
     * 출발역에 정차 중 곧바로 울리지 않도록 "실제 출발"을 판정하는 최소 진행률(출발역 → 다음 역 방향).
     */
    public static final double DEPARTED_MIN_PROGRESS = 0.30;

    /** GPS·실시간 정보가 전혀 없을 때 알림이 영영 나오지 않지 않도록 하는 안전 발화 시간(ms). */
    public static final long ORIGIN_FALLBACK_MS = 120000L;

    /** 알림 기준 정류장이 출발역(index 0)인지 (예: 여의도 → 신길 1개 역 구간, 1역 전 기준). */
    public static boolean triggerIsAtOrigin(int alightIndex, int threshold) {
        return alightIndex > 0 && triggerStopIndex(alightIndex, threshold) == 0;
    }

    /**
     * 출발역 기준 알림(triggerStopIndex == 0)의 발화 가능 여부 (v2.1).
     * 기존 shouldTriggerByProgress / shouldTriggerByGeofence 는 그대로 두고, 서비스에서 이 게이트를
     * 추가로 통과해야 발화한다.
     *  1) 진행률이 출발역을 벗어나 다음 역 방향으로 DEPARTED_MIN_PROGRESS 이상 진행했거나,
     *  2) 도착(환승)역 반경 안에 들어왔거나(명백히 이동함),
     *  3) 진행 정보가 전혀 없으면 ORIGIN_FALLBACK_MS 경과 후 안전하게 발화.
     *
     * @param progressIndex            현재 진행 인덱스 (GPS·실시간 융합, 모르면 0 미만)
     * @param distanceToAlightMeters   도착(환승)역까지 직선거리 (모르면 0 미만)
     * @param radiusMeters             지오펜스 반경
     * @param elapsedSinceLegStartMs   이 구간 감시 시작 후 경과 시간(ms)
     */
    public static boolean originDepartureGate(double progressIndex, double distanceToAlightMeters,
                                              double radiusMeters, long elapsedSinceLegStartMs) {
        if (progressIndex >= DEPARTED_MIN_PROGRESS) return true;
        if (distanceToAlightMeters >= 0 && distanceToAlightMeters <= radiusMeters) return true;
        return elapsedSinceLegStartMs >= ORIGIN_FALLBACK_MS;
    }

    /** 진행률 기준: N역 전 정류장에 도착하기 직전(0.15역 전)부터 발화. */
    public static boolean shouldTriggerByProgress(Progress p, int alightIndex, int threshold) {
        if (p == null || !p.valid) return false;
        int idx = triggerStopIndex(alightIndex, threshold);
        return p.index >= idx - 0.15;
    }

    /** 지오펜스 기준: N역 전 정류장의 반경 안에 들어오면 발화. */
    public static boolean shouldTriggerByGeofence(List<StopPoint> stops, double lat, double lng,
                                                  int alightIndex, int threshold, double radiusMeters) {
        if (stops == null || stops.isEmpty()) return false;
        if (lat == 0.0 && lng == 0.0) return false;
        int idx = Math.min(stops.size() - 1, triggerStopIndex(alightIndex, threshold));
        double d = SubwayRepository.haversineMeters(lat, lng, stops.get(idx).lat, stops.get(idx).lng);
        return d <= radiusMeters;
    }

    /** 도착(하차) 정류장 자체의 반경 안에 있는지 (버스 GPS 전용 모드). */
    public static boolean withinAlightRadius(RouteLeg leg, double lat, double lng, double radiusMeters) {
        if (leg == null || leg.stops == null || leg.stops.isEmpty()) return false;
        if (lat == 0.0 && lng == 0.0) return false;
        StopPoint t = leg.stops.get(leg.stops.size() - 1);
        return SubwayRepository.haversineMeters(lat, lng, t.lat, t.lng) <= radiusMeters;
    }

    /**
     * 급행 열차일 때 N역 전 기준이 되는 정류장 인덱스.
     * 급행 정차역 목록(express=true)을 기준으로 도착역 이전 N번째 급행역을 찾는다.
     * 도착역이 급행 정차역이 아니면 -1 (급행 로직 사용 불가 → 완행 기준 사용).
     */
    public static int expressTriggerIndex(RouteLeg leg, int threshold) {
        if (leg == null || leg.stops == null || leg.stops.isEmpty()) return -1;
        int alight = leg.alightIndex();
        if (!leg.stops.get(alight).express) return -1;
        List<Integer> ex = new ArrayList<>();
        for (int i = 0; i < leg.stops.size(); i++) {
            if (leg.stops.get(i).express) ex.add(i);
        }
        int alightPos = ex.indexOf(alight);
        if (alightPos < 0) return -1;
        int pos = Math.max(0, alightPos - Math.max(1, threshold));
        return ex.get(pos);
    }

    /** 진행률·지오펜스 중 하나라도 충족하면 발화 (완행 기준). */
    public static boolean evaluate(Progress p, List<StopPoint> stops, double lat, double lng,
                                   int alightIndex, int threshold, double radiusMeters) {
        boolean progressHit = shouldTriggerByProgress(p, alightIndex, threshold);
        boolean geoHit = shouldTriggerByGeofence(stops, lat, lng, alightIndex, threshold, radiusMeters);
        return progressHit || geoHit;
    }

    public static String stationWithSuffix(String name, boolean bus) {
        if (name == null) return "";
        if (bus) return name;
        return name.endsWith("역") ? name : name + "역";
    }

    /** 다음 구간(환승) 안내 문구: "2호선으로 갈아타세요." / "1000번 버스로 갈아타세요." */
    public static String transferInstruction(RouteLeg nextLeg) {
        if (nextLeg == null) return "";
        if (nextLeg.isBus()) {
            String rn = nextLeg.routeName == null ? "" : nextLeg.routeName;
            if (rn.isEmpty()) return "다음 버스로 갈아타세요.";
            return rn + (rn.endsWith("번") ? " 버스로 갈아타세요." : "번 버스로 갈아타세요.");
        }
        String ln = nextLeg.lineName == null ? "" : nextLeg.lineName;
        return ln + "으로 갈아타세요.";
    }

    /**
     * 한국어 TTS 안내 문구 생성.
     *
     * @param transfer      환승 알림이면 true, 최종 도착(하차)이면 false
     * @param stopsBefore   설정된 N (1/2/3)
     * @param targetName    환승역/도착역(정류장) 이름
     * @param bus           버스 구간이면 true
     * @param nextLeg       환승 후 다음 구간 (없으면 null)
     */
    public static String buildAnnouncement(boolean transfer, int stopsBefore, String targetName,
                                           boolean bus, RouteLeg nextLeg) {
        int n = Math.max(1, Math.min(3, stopsBefore));
        String target = targetName == null ? "" : targetName;
        if (bus) {
            if (transfer) {
                return "곧 환승 정류장입니다. " + n + "정류장 전입니다. 다음 " + target + "에서 "
                        + transferInstruction(nextLeg);
            }
            if (n <= 1) {
                return "곧 하차 정류장입니다. 다음 정류장은 " + target + "입니다.";
            }
            return "곧 하차 정류장입니다. " + n + "정류장 전입니다. 다음 정류장은 " + target + "입니다.";
        }
        String targetStation = stationWithSuffix(target, false);
        if (transfer) {
            if (n <= 1) {
                return "곧 환승역입니다. 다음 역은 " + targetStation + "입니다. " + transferInstruction(nextLeg);
            }
            return n + "개 역 뒤에 환승역 " + targetStation + "입니다. " + transferInstruction(nextLeg);
        }
        if (n <= 1) {
            return "곧 도착역입니다. 다음 역은 " + targetStation + "입니다.";
        }
        return n + "개 역 뒤에 도착역 " + targetStation + "입니다.";
    }

    // ================= v2.7: 도착역 도착 판정 · 도착 알림 문구 =================

    /** 도착 판정 진행률 허용 오차: 진행 인덱스가 도착역(alight)의 0.05역 이내면 도착으로 본다. */
    public static final double ARRIVAL_PROGRESS_EPS = 0.05;

    /**
     * v2.7: 지하철 도착역 도착 판정 (사전 알림이 발화된 뒤에만 호출해야 한다 — 출발역 즉시 발화 방지).
     *  - 실시간 열차 위치가 도착역(또는 그 이후 역)에 있으면 도착 (remainingStops == 0)
     *  - GPS가 도착역 반경 안이면 도착
     *  - GPS 진행률이 도착역 바로 앞(0.05역 이내)까지 오면 도착
     *
     * @param alightIndex              도착역 인덱스 (leg.alightIndex())
     * @param liveFresh                실시간 열차 위치가 신선한지 (60초 이내)
     * @param liveStopIndex            실시간 열차가 서 있는 역 인덱스 (모르면 -1)
     * @param progressIndex            GPS 진행 인덱스 (모르면 0 미만)
     * @param gpsDistanceToAlightMeters GPS → 도착역 직선거리 (모르면 0 미만)
     * @param radiusMeters             도착역 지오펜스 반경
     */
    public static boolean hasArrivedSubway(int alightIndex, boolean liveFresh, int liveStopIndex,
                                           double progressIndex, double gpsDistanceToAlightMeters, double radiusMeters) {
        boolean gpsInRadius = gpsDistanceToAlightMeters >= 0 && gpsDistanceToAlightMeters <= radiusMeters;
        if (alightIndex <= 0) return gpsInRadius;
        if (liveFresh && liveStopIndex >= 0 && liveStopIndex >= alightIndex) return true;
        if (gpsInRadius) return true;
        return progressIndex >= 0 && progressIndex >= alightIndex - ARRIVAL_PROGRESS_EPS;
    }

    /**
     * v2.7: 버스 도착 정류장 도착 판정.
     *  - 실시간 버스가 하차 정류장에 도착 (locationNo == 0)
     *  - GPS가 하차 정류장 반경 안
     *  - GPS 진행률이 하차 정류장 바로 앞(0.05정류장 이내)까지 오면 도착
     */
    public static boolean hasArrivedBus(int alightIndex, boolean busLive, int busLocationNo,
                                        double progressIndex, double gpsDistanceToAlightMeters, double radiusMeters) {
        boolean gpsInRadius = gpsDistanceToAlightMeters >= 0 && gpsDistanceToAlightMeters <= radiusMeters;
        if (alightIndex <= 0) return gpsInRadius;
        if (busLive && busLocationNo == 0) return true;
        if (gpsInRadius) return true;
        return progressIndex >= 0 && progressIndex >= alightIndex - ARRIVAL_PROGRESS_EPS;
    }

    /**
     * v2.7: 도착역 도착 하차 알림 TTS 문구.
     *  - 최종 지하철 도착: "도착역 병점역에 도착했습니다. 지금 내려 주세요."
     *  - 최종 버스 하차:   "도착 정류장 병점역후문에 도착했습니다. 지금 내려 주세요."
     *  - 환승역 도착:      "환승역 신길역에 도착했습니다. 1호선으로 갈아타세요."
     */
    public static String buildArrivalAnnouncement(boolean transfer, String targetName, boolean bus, RouteLeg nextLeg) {
        String target = targetName == null ? "" : targetName.trim();
        if (transfer) {
            if (bus) return "환승 정류장 " + target + "에 도착했습니다. " + transferInstruction(nextLeg);
            return "환승역 " + stationWithSuffix(target, false) + "에 도착했습니다. " + transferInstruction(nextLeg);
        }
        if (bus) return "도착 정류장 " + target + "에 도착했습니다. 지금 내려 주세요.";
        return "도착역 " + stationWithSuffix(target, false) + "에 도착했습니다. 지금 내려 주세요.";
    }
}
