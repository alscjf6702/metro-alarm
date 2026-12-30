package com.mincheol.metrobusalarm.core;

import com.mincheol.metrobusalarm.net.BusApi;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v2.5: 정류장 도착 정보(경기 GBIS · 서울 버스)를 화면 행으로 정리하는 순수 포매터.
 */
public final class BusArrivalFormatter {

    public static class Row {
        public String route = "";     // "1000번 · 서울역 방면"
        public String arrival = "";   // "약 3분 후" / "곧 도착"
        public String stops = "";     // "2정류장 전"
        public String status = "";    // "운행 중" / "운행 종료" / "운행 대기"
        public String extra = "";     // "다음 버스 12분 후" 등
        public boolean ended = false;
    }

    private BusArrivalFormatter() {
    }

    public static Row fromGbis(BusApi.BusArrival a) {
        Row r = new Row();
        if (a == null) return r;
        String name = a.routeName == null ? "" : a.routeName.trim();
        if (name.isEmpty()) name = "버스";
        else if (!name.endsWith("번")) name = name + "번";
        String dest = a.routeDestName == null ? "" : a.routeDestName.trim();
        r.route = dest.isEmpty() ? name : name + " · " + dest + " 방면";

        if ("STOP".equalsIgnoreCase(a.flag)) {
            r.arrival = "운행 종료";
            r.ended = true;
        } else if (a.predictTime1 >= 0) {
            r.arrival = a.predictTime1 <= 0 ? "곧 도착" : "약 " + a.predictTime1 + "분 후";
        } else if (a.predictTimeSec1 >= 0) {
            if (a.predictTimeSec1 <= 60) r.arrival = "곧 도착";
            else r.arrival = "약 " + ((a.predictTimeSec1 + 59) / 60) + "분 후";
        } else {
            r.arrival = "도착 정보 없음";
        }
        if (a.locationNo1 >= 0) {
            r.stops = a.locationNo1 == 0 ? "곧 도착" : a.locationNo1 + "정류장 전";
        }
        r.status = r.ended ? "운행 종료" : "운행 중";
        if (a.stationNm1 != null && !a.stationNm1.isEmpty() && !r.ended) {
            r.extra = "현재 " + a.stationNm1 + " 부근";
        }
        return r;
    }

    public static Row fromSeoul(BusApi.SeoulStopArrival a) {
        Row r = new Row();
        if (a == null) return r;
        String route = a.routeLabel();
        String dir = a.adirection == null ? "" : a.adirection.trim();
        r.route = dir.isEmpty() ? route : route + " · " + dir + " 방면";

        String raw = a.arrmsg1 == null ? "" : a.arrmsg1.trim();
        r.status = a.statusLabel();
        r.ended = r.status.contains("운행 종료");
        r.arrival = normalizeSeoulArrival(raw, r.ended);
        r.stops = remainingStops(raw);
        String second = a.arrmsg2 == null ? "" : a.arrmsg2.trim();
        if (!second.isEmpty() && !second.contains("운행종료")) {
            r.extra = "다음 버스 " + normalizeSeoulArrival(second, false);
        }
        return r;
    }

    /** "3분 20초후[2번째 전]" → "약 3분 후", "곧 도착" → "곧 도착". */
    public static String normalizeSeoulArrival(String raw, boolean ended) {
        if (ended) return "운행 종료";
        if (raw == null) return "도착 정보 없음";
        String s = raw.trim();
        if (s.isEmpty()) return "도착 정보 없음";
        if (s.contains("곧 도착")) return "곧 도착";
        if (s.contains("운행종료") || s.contains("운행 종료")) return "운행 종료";
        Matcher m = Pattern.compile("(\\d+)\\s*분").matcher(s);
        if (m.find()) {
            try {
                int min = Integer.parseInt(m.group(1));
                return min <= 0 ? "곧 도착" : "약 " + min + "분 후";
            } catch (Exception ignored) {
            }
        }
        return s;
    }

    /** "[2번째 전]" → "2정류장 전". 없으면 "". */
    public static String remainingStops(String raw) {
        if (raw == null) return "";
        Matcher m = Pattern.compile("\\[?\\s*(\\d+)\\s*번째\\s*전\\s*\\]?").matcher(raw);
        if (m.find()) {
            try {
                int n = Integer.parseInt(m.group(1));
                return n <= 0 ? "곧 도착" : n + "정류장 전";
            } catch (Exception ignored) {
            }
        }
        return "";
    }
}
