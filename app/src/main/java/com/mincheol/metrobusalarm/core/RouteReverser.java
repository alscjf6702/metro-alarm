package com.mincheol.metrobusalarm.core;

import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import java.util.ArrayList;
import java.util.List;

/**
 * v2.5: '⇄ 역방향' 원탭 경로 반전.
 *
 * - 구간 순서를 역순으로 뒤집고, 각 구간의 출발↔도착·정류장 순서를 반전한다.
 * - 지하철 구간은 SubwayData 노선 그래프에서 반대 방향 정류장 목록을 다시 계산한다
 *   (1호선 구로 분기처럼 지선이 이어진 노선도 노선 내부 탐색으로 정확히 계산).
 * - 버스 구간은 저장된 정류장/좌표 순서를 반전한다. 경기도 GBIS·서울 버스처럼
 *   routeId가 방향별로 고정된 구간은 반대 방향 실시간 조회가 불가능하므로 routeId를 비워
 *   GPS 기준 구간으로 안전하게 반전하고 그 사실을 안내한다.
 * - 정류장 정보가 부족해 뒤집을 수 없는 버스 구간은 전체를 바꾸지 않고 친절한 안내 메시지를 돌려준다.
 */
public final class RouteReverser {

    public static class Result {
        public boolean ok = false;
        public List<RouteLeg> legs = new ArrayList<>();
        public String message = "";
        /** 버스 구간을 GPS 기준으로만 반전했는지 (토스트 안내용). */
        public boolean busGpsFallback = false;
    }

    private RouteReverser() {
    }

    /**
     * 구간 목록을 역방향으로 뒤집는다. 원본 목록/구간은 변경하지 않는다.
     *
     * @param legs 원본 구간 목록 (수정하지 않음)
     * @param repo 지하철 노선 데이터 (null이면 저장된 stops 역순으로 폴백)
     */
    public static Result reverse(List<RouteLeg> legs, SubwayRepository repo) {
        Result r = new Result();
        if (legs == null || legs.isEmpty()) {
            r.ok = false;
            r.message = "뒤집을 경로가 없습니다. 지하철·버스 탭에서 구간을 먼저 추가하세요.";
            return r;
        }
        List<RouteLeg> out = new ArrayList<>();
        boolean gpsFallback = false;
        for (int i = legs.size() - 1; i >= 0; i--) {
            RouteLeg orig = legs.get(i);
            if (orig == null) {
                r.ok = false;
                r.message = "경로 정보가 비어 있어 역방향으로 되돌릴 수 없어요.";
                return r;
            }
            if (orig.isBus()) {
                RouteLeg rev = reverseBusLeg(orig);
                if (rev == null) {
                    r.ok = false;
                    r.message = busImpossibleMessage(orig);
                    return r;
                }
                if (orig.routeId != null && !orig.routeId.isEmpty()) gpsFallback = true;
                out.add(rev);
            } else {
                RouteLeg rev = reverseSubwayLeg(orig, repo);
                if (rev == null) {
                    r.ok = false;
                    r.message = "지하철 구간의 역 정보가 부족해 역방향으로 되돌릴 수 없어요 (" + safeName(orig.fromName)
                            + " ↔ " + safeName(orig.toName) + ").";
                    return r;
                }
                out.add(rev);
            }
        }
        r.ok = true;
        r.legs = out;
        r.busGpsFallback = gpsFallback;
        String from = out.get(0).fromName;
        String to = out.get(out.size() - 1).toName;
        r.message = "경로를 역방향으로 뒤집었습니다";
        if (from != null && !from.isEmpty() && to != null && !to.isEmpty()) {
            r.message += " · " + from + " → " + to;
        }
        if (gpsFallback) {
            r.message += "\n버스 구간은 반대 방향 실시간 정보가 없어 GPS 정류장 기준으로 반전했어요.";
        }
        return r;
    }

    private static String safeName(String s) {
        return s == null ? "" : s;
    }

    private static String busImpossibleMessage(RouteLeg leg) {
        if (leg.stops == null || leg.stops.size() < 2) {
            return "이 버스 구간은 정류장 정보가 2곳 미만이라 역방향으로 되돌릴 수 없어요. 버스 탭에서 하차 정류장까지 다시 지정해 주세요.";
        }
        String from = leg.fromName == null ? "" : leg.fromName.trim();
        String to = leg.toName == null ? "" : leg.toName.trim();
        if (from.isEmpty() || to.isEmpty() || from.equals(to)) {
            return "이 버스 구간은 출발·도착 정류장이 같거나 비어 있어 역방향으로 되돌릴 수 없어요. 버스 탭에서 구간을 다시 만들어 주세요.";
        }
        boolean anyCoord = false;
        for (StopPoint sp : leg.stops) {
            if (sp != null && (sp.lat != 0.0 || sp.lng != 0.0)) {
                anyCoord = true;
                break;
            }
        }
        if (!anyCoord) {
            return "이 버스 구간은 정류장 좌표가 없어 역방향 GPS 알림을 만들 수 없어요. 버스 탭에서 정류장을 다시 선택해 주세요.";
        }
        return "이 버스 구간은 역방향 정보를 만들 수 없어요. 버스 탭에서 반대 방향 구간을 다시 선택해 주세요.";
    }

    /** 지하철 구간 반전: SubwayData 노선 역방향 정류장 재계산(+불가 시 저장된 stops 역순 폴백). */
    public static RouteLeg reverseSubwayLeg(RouteLeg leg, SubwayRepository repo) {
        if (leg == null) return null;
        String from = leg.fromName == null ? "" : leg.fromName.trim();
        String to = leg.toName == null ? "" : leg.toName.trim();
        List<StopPoint> stops = null;
        if (repo != null && !from.isEmpty() && !to.isEmpty() && !from.equals(to)) {
            stops = repo.lineStopsBetween(leg.lineId, to, from);
        }
        if ((stops == null || stops.size() < 2) && leg.stops != null && leg.stops.size() >= 2) {
            stops = reverseStops(leg.stops);
        }
        if (stops == null || stops.size() < 2) return null;
        if (from.isEmpty()) from = stops.get(stops.size() - 1).name;
        if (to.isEmpty()) to = stops.get(0).name;
        if (from.isEmpty() || to.isEmpty() || from.equals(to)) return null;

        RouteLeg rev = copyMeta(leg);
        rev.fromName = to;
        rev.fromLat = leg.toLat;
        rev.fromLng = leg.toLng;
        rev.fromId = leg.toId == null ? "" : leg.toId;
        rev.toName = from;
        rev.toLat = leg.fromLat;
        rev.toLng = leg.fromLng;
        rev.toId = leg.fromId == null ? "" : leg.fromId;
        rev.stops = stops;
        rev.dir = from + " 방면";
        return rev;
    }

    /** 버스 구간 반전: 출발↔도착·정류장 순서 반전. 방향별 routeId는 비워 GPS 기준으로 안전 전환. */
    public static RouteLeg reverseBusLeg(RouteLeg leg) {
        if (leg == null) return null;
        List<StopPoint> stops;
        if (leg.stops != null && leg.stops.size() >= 2) {
            stops = reverseStops(leg.stops);
        } else if (leg.fromName != null && leg.toName != null
                && !leg.fromName.trim().isEmpty() && !leg.toName.trim().isEmpty()
                && !leg.fromName.trim().equals(leg.toName.trim())
                && (leg.fromLat != 0.0 || leg.fromLng != 0.0) && (leg.toLat != 0.0 || leg.toLng != 0.0)) {
            stops = new ArrayList<>();
            stops.add(copyStop(leg.toName, leg.toLat, leg.toLng, leg.toId));
            stops.add(copyStop(leg.fromName, leg.fromLat, leg.fromLng, leg.fromId));
        } else {
            return null;
        }
        String from = leg.fromName == null ? "" : leg.fromName.trim();
        String to = leg.toName == null ? "" : leg.toName.trim();
        if (from.isEmpty()) from = stops.get(stops.size() - 1).name;
        if (to.isEmpty()) to = stops.get(0).name;
        if (from.isEmpty() || to.isEmpty() || from.equals(to)) return null;
        boolean anyCoord = false;
        for (StopPoint sp : stops) {
            if (sp != null && (sp.lat != 0.0 || sp.lng != 0.0)) {
                anyCoord = true;
                break;
            }
        }
        if (!anyCoord) return null;

        RouteLeg rev = copyMeta(leg);
        rev.fromName = to;
        rev.fromLat = leg.toLat;
        rev.fromLng = leg.toLng;
        rev.fromId = leg.toId == null ? "" : leg.toId;
        rev.toName = from;
        rev.toLat = leg.fromLat;
        rev.toLng = leg.fromLng;
        rev.toId = leg.fromId == null ? "" : leg.fromId;
        // 승차/하차 순번도 서로 바꾼다 (방향별 routeId를 비우므로 참고값)
        rev.boardOrder = leg.staOrder;
        rev.staOrder = leg.boardOrder;
        rev.stops = stops;

        boolean routeBound = leg.routeId != null && !leg.routeId.isEmpty();
        if (routeBound) {
            // GBIS/서울 버스 routeId는 방향별 ID라 반대 방향에 그대로 쓸 수 없다.
            // 실시간 조회가 잘못된 방향 데이터를 가져오지 않도록 비우고 GPS 기준으로 동작시킨다.
            rev.routeId = "";
            rev.boardOrder = 0;
            rev.staOrder = 0;
            rev.routeSource = "REVERSED";
            rev.dir = from + " 방면 · GPS 기준";
        } else if (leg.dir != null && leg.dir.contains("GPS")) {
            rev.dir = leg.dir;
        } else {
            rev.dir = from + " 방면";
        }
        return rev;
    }

    private static RouteLeg copyMeta(RouteLeg src) {
        RouteLeg rev = new RouteLeg();
        rev.type = src.type;
        rev.lineId = src.lineId == null ? "" : src.lineId;
        rev.lineName = src.lineName == null ? "" : src.lineName;
        rev.lineColor = src.lineColor == null ? "#5B8DEF" : src.lineColor;
        rev.routeName = src.routeName == null ? "" : src.routeName;
        rev.routeId = src.routeId == null ? "" : src.routeId;
        rev.routeSource = src.routeSource == null ? "" : src.routeSource;
        rev.subwayId = src.subwayId;
        rev.apiLineName = src.apiLineName == null ? "" : src.apiLineName;
        rev.dir = src.dir == null ? "" : src.dir;
        return rev;
    }

    private static List<StopPoint> reverseStops(List<StopPoint> stops) {
        List<StopPoint> out = new ArrayList<>();
        for (int i = stops.size() - 1; i >= 0; i--) {
            StopPoint sp = stops.get(i);
            if (sp == null) continue;
            StopPoint c = copyStop(sp.name, sp.lat, sp.lng, sp.id);
            c.express = sp.express;
            out.add(c);
        }
        return out;
    }

    private static StopPoint copyStop(String name, double lat, double lng, String id) {
        StopPoint c = new StopPoint(name == null ? "" : name, lat, lng, id == null ? "" : id);
        return c;
    }
}
