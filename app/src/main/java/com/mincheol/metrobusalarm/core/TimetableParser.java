package com.mincheol.metrobusalarm.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * v2.5: 서울 열린데이터광장 '지하철역별 열차 시간표' JSON 파서.
 *
 * 응답 예 (SearchSTNTimeTableByIDService):
 * {"SearchSTNTimeTableByIDService":{"list_total_count":239,"RESULT":{"CODE":"INFO-000","MESSAGE":"정상 처리되었습니다"},
 *   "row":[{"LINE_NUM":"02호선","FR_CODE":"222","STATION_CD":"0222","STATION_NM":"강남","TRAIN_NO":"2016",
 *           "ARRIVETIME":"05:35:30","LEFTTIME":"05:36:00","SUBWAYSNAME":"삼성","SUBWAYENAME":"성수",
 *           "WEEK_TAG":"1","INOUT_TAG":"1","EXPRESS_YN":"G", ...}]}}
 * 역명 검색 (SearchInfoBySubwayNameService):
 * {"SearchInfoBySubwayNameService":{"RESULT":{"CODE":"INFO-000",...},
 *   "row":[{"STATION_CD":"0150","STATION_NM":"서울역","LINE_NUM":"01호선","FR_CODE":"133"}]}}
 *
 * 실패 코드(INFO-200, ERROR-332 등)나 깨진 JSON은 절대 크래시하지 않고 TimetableException 으로 안내한다.
 */
public final class TimetableParser {

    public static class TimetableException extends Exception {
        public final String code;

        public TimetableException(String code, String message) {
            super(message == null ? "" : message);
            this.code = code == null ? "" : code;
        }
    }

    public static class StationCode {
        public String stationCd = "";
        public String stationName = "";
        public String lineNum = "";
        public String frCode = "";
    }

    public static class Entry {
        public String lineNum = "";
        public String stationCd = "";
        public String stationName = "";
        public String trainNo = "";
        public String arrivalTime = "";
        public String leftTime = "";
        public String via = "";
        public String dest = "";
        public String weekTag = "";
        public String inoutTag = "";
        public String expressYn = "";
        /** 자정 기준 분(예: 05:36 → 336, 24:48 → 1488). 파싱 불가 시 -1. */
        public int minutes = -1;

        public String hhmm() {
            return TimetableParser.hhmm(minutes);
        }

        public boolean isExpressLike() {
            if (expressYn == null) return false;
            String v = expressYn.trim().toUpperCase(Locale.US);
            return v.equals("Y") || v.equals("급행") || v.equals("E") || v.equals("EXPRESS");
        }

        /** 예: "삼성 방면 · 성수행" */
        public String directionLabel() {
            String a = via == null ? "" : via.trim();
            String b = dest == null ? "" : dest.trim();
            if (!a.isEmpty() && !b.isEmpty() && !a.equals(b)) return a + " 방면 · " + b + "행";
            if (!b.isEmpty()) return b + " 방면";
            if (!a.isEmpty()) return a + " 방면";
            return "";
        }
    }

    private TimetableParser() {
    }

    // ---------- JSON 유틸 (대소문자/언더스코어 변형 허용) ----------

    private static String norm(String k) {
        return k == null ? "" : k.replace("_", "").replace("-", "").toUpperCase(Locale.US);
    }

    public static String optStringAny(JSONObject o, String... names) {
        if (o == null) return "";
        for (String n : names) {
            if (o.has(n) && !o.isNull(n)) {
                String s = o.optString(n, "");
                if (s != null) return s.trim();
            }
        }
        // 키 표기가 다른 경우(예: stationCd, station_cd)를 대소문자/언더스코어 무시로 찾는다.
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            String nk = norm(k);
            for (String n : names) {
                if (nk.equals(norm(n))) {
                    String s = o.optString(k, "");
                    return s == null ? "" : s.trim();
                }
            }
        }
        return "";
    }

    private static JSONObject findServiceObject(JSONObject root) {
        if (root == null) return null;
        String[] known = {
                "SearchSTNTimeTableByIDService",
                "SearchSTNTimeTableByFRCodeService",
                "SearchInfoBySubwayNameService"
        };
        for (String k : known) {
            JSONObject o = root.optJSONObject(k);
            if (o != null) return o;
        }
        // 알 수 없는 서비스 이름이어도 row/RESULT 를 가진 객체가 있으면 사용
        Iterator<String> it = root.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = root.opt(k);
            if (v instanceof JSONObject) {
                JSONObject o = (JSONObject) v;
                if (o.has("row") || o.has("RESULT") || o.has("list_total_count")) return o;
            }
        }
        return null;
    }

    /** RESULT/errorMessage 의 CODE 가 INFO-000 이 아니면 TimetableException. */
    private static void checkResultCode(JSONObject root, JSONObject svc) throws TimetableException {
        if (root != null) {
            JSONObject em = root.optJSONObject("errorMessage");
            if (em != null) {
                String code = optStringAny(em, "code");
                String msg = optStringAny(em, "message", "msg");
                if (!code.isEmpty() && !"INFO-000".equals(code)) {
                    throw new TimetableException(code, msg.isEmpty() ? code : msg);
                }
            }
            JSONObject r = root.optJSONObject("RESULT");
            if (r != null) checkResult(r);
            String direct = optStringAny(root, "RESULT", "CODE");
            if (root.has("RESULT") && !(root.opt("RESULT") instanceof JSONObject)) {
                if (!direct.isEmpty() && !"INFO-000".equals(direct)) {
                    throw new TimetableException(direct, optStringAny(root, "MESSAGE", "errorMessage"));
                }
            }
        }
        if (svc != null) {
            JSONObject r = svc.optJSONObject("RESULT");
            if (r != null) checkResult(r);
        }
    }

    private static void checkResult(JSONObject result) throws TimetableException {
        String code = optStringAny(result, "CODE");
        String msg = optStringAny(result, "MESSAGE", "MSG");
        if (!code.isEmpty() && !"INFO-000".equals(code)) {
            throw new TimetableException(code, msg.isEmpty() ? code : msg);
        }
    }

    private static List<JSONObject> rows(JSONObject svc) {
        List<JSONObject> out = new ArrayList<>();
        if (svc == null) return out;
        Object row = svc.opt("row");
        if (row instanceof JSONArray) {
            JSONArray arr = (JSONArray) row;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(o);
            }
        } else if (row instanceof JSONObject) {
            out.add((JSONObject) row);
        }
        return out;
    }

    // ---------- 파싱 ----------

    public static List<StationCode> parseStationCodes(String json) throws TimetableException {
        JSONObject root;
        try {
            root = new JSONObject(json == null ? "" : json);
        } catch (Exception e) {
            throw new TimetableException("", "응답 형식 오류");
        }
        JSONObject svc = findServiceObject(root);
        if (svc == null) {
            // 알 수 없는 응답도 RESULT/errorMessage 가 있으면 그 코드를 살려 안내
            checkResultCode(root, null);
            throw new TimetableException("", "응답 형식 오류");
        }
        checkResultCode(root, svc);
        List<StationCode> out = new ArrayList<>();
        for (JSONObject o : rows(svc)) {
            StationCode sc = new StationCode();
            sc.stationCd = optStringAny(o, "STATION_CD", "station_cd", "stationCd");
            sc.stationName = optStringAny(o, "STATION_NM", "station_nm", "stationNm");
            sc.lineNum = optStringAny(o, "LINE_NUM", "line_num", "lineNum");
            sc.frCode = optStringAny(o, "FR_CODE", "fr_code", "frCode");
            if (!sc.stationCd.isEmpty() || !sc.stationName.isEmpty()) out.add(sc);
        }
        return out;
    }

    public static List<Entry> parseTimetable(String json) throws TimetableException {
        JSONObject root;
        try {
            root = new JSONObject(json == null ? "" : json);
        } catch (Exception e) {
            throw new TimetableException("", "응답 형식 오류");
        }
        JSONObject svc = findServiceObject(root);
        if (svc == null) {
            checkResultCode(root, null);
            throw new TimetableException("", "응답 형식 오류");
        }
        checkResultCode(root, svc);
        List<Entry> out = new ArrayList<>();
        for (JSONObject o : rows(svc)) {
            Entry e = new Entry();
            e.lineNum = optStringAny(o, "LINE_NUM");
            e.stationCd = optStringAny(o, "STATION_CD");
            e.stationName = optStringAny(o, "STATION_NM");
            e.trainNo = optStringAny(o, "TRAIN_NO");
            e.arrivalTime = optStringAny(o, "ARRIVETIME", "ARRIVE_TIME");
            e.leftTime = optStringAny(o, "LEFTTIME", "LEFT_TIME");
            e.via = optStringAny(o, "SUBWAYSNAME");
            e.dest = optStringAny(o, "SUBWAYENAME");
            e.weekTag = optStringAny(o, "WEEK_TAG");
            e.inoutTag = optStringAny(o, "INOUT_TAG");
            e.expressYn = optStringAny(o, "EXPRESS_YN");
            int m = toMinutes(e.leftTime);
            if (m < 0) m = toMinutes(e.arrivalTime);
            e.minutes = m;
            if (e.minutes >= 0 || !e.trainNo.isEmpty()) out.add(e);
        }
        return out;
    }

    // ---------- 시간 유틸 ----------

    /** "05:36:00" · "053600" · "5:36" · "24:48:40" → 분(自정 기준). 실패 시 -1. */
    public static int toMinutes(String time) {
        if (time == null) return -1;
        String s = time.trim();
        if (s.isEmpty()) return -1;
        int h = -1, m = -1;
        try {
            if (s.contains(":")) {
                String[] parts = s.split(":");
                if (parts.length < 2) return -1;
                h = Integer.parseInt(parts[0].trim());
                m = Integer.parseInt(parts[1].trim());
            } else {
                String d = s.replaceAll("[^0-9]", "");
                if (d.length() < 3) return -1;
                if (d.length() == 3) {
                    h = Integer.parseInt(d.substring(0, 1));
                    m = Integer.parseInt(d.substring(1, 3));
                } else if (d.length() == 4) {
                    h = Integer.parseInt(d.substring(0, 2));
                    m = Integer.parseInt(d.substring(2, 4));
                } else {
                    if (d.length() == 5) d = "0" + d;
                    h = Integer.parseInt(d.substring(0, 2));
                    m = Integer.parseInt(d.substring(2, 4));
                }
            }
        } catch (Exception e) {
            return -1;
        }
        if (h < 0 || h > 47 || m < 0 || m >= 60) return -1;
        return h * 60 + m;
    }

    public static String hhmm(int minutes) {
        if (minutes < 0) return "";
        return String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60);
    }

    public static int nowMinutes(int hour, int minute) {
        return hour * 60 + minute;
    }

    /** 지금(nowMinutes) 이후에 출발하는 열차만 시간순으로 limit 개까지. */
    public static List<Entry> upcoming(List<Entry> entries, int nowMinutes, int limit) {
        List<Entry> out = new ArrayList<>();
        if (entries == null) return out;
        for (Entry e : entries) {
            if (e != null && e.minutes >= 0 && e.minutes >= nowMinutes) out.add(e);
        }
        Collections.sort(out, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return Integer.compare(a.minutes, b.minutes);
            }
        });
        if (limit > 0 && out.size() > limit) return new ArrayList<>(out.subList(0, limit));
        return out;
    }

    /** "첫차 05:35 · 막차 24:48 · 총 239편" (비어 있으면 ""). */
    public static String summary(List<Entry> entries) {
        if (entries == null || entries.isEmpty()) return "";
        int min = Integer.MAX_VALUE, max = -1, count = 0;
        for (Entry e : entries) {
            if (e == null || e.minutes < 0) continue;
            count++;
            if (e.minutes < min) min = e.minutes;
            if (e.minutes > max) max = e.minutes;
        }
        if (count == 0) return "";
        return "첫차 " + hhmm(min) + " · 막차 " + hhmm(max) + " · 총 " + count + "편";
    }

    /** 요일에 맞는 기본 주차 구분: 평일 1 / 토요일 2 / 일요일(휴일) 3. */
    public static int weekTagForDayOfWeek(int dayOfWeek) {
        if (dayOfWeek == Calendar.SATURDAY) return 2;
        if (dayOfWeek == Calendar.SUNDAY) return 3;
        return 1;
    }

    /** 실패 코드/원인을 사용자에게 친절하게 안내하는 문구. */
    public static String friendlyError(String code, String message) {
        String c = code == null ? "" : code.trim();
        String m = message == null ? "" : message.trim();
        String reason = "";
        if (!m.isEmpty() && !c.isEmpty() && !m.contains(c)) reason = m + " (" + c + ")";
        else if (!m.isEmpty()) reason = m;
        else if (!c.isEmpty()) reason = c;
        String s = "시간표를 불러오지 못했습니다";
        if (!reason.isEmpty()) s += " (" + reason + ")";
        return s + ". 서울 열린데이터광장에서 '서울시 지하철역별 열차 시간표' 활용신청 또는 별도 키가 필요할 수 있어요.";
    }
}
