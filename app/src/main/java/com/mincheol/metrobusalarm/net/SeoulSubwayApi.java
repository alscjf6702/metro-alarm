package com.mincheol.metrobusalarm.net;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 서울 열린데이터광장 실시간 지하철 API.
 * - realtimeStationArrival (역별 도착정보)
 * - realtimePosition (노선별 실시간 열차위치)
 */
public class SeoulSubwayApi {
    // v2.2: swopenapi는 https가 막히는 망이 있어(실측 https 타임아웃, http 정상) HTTP를 먼저 시도한다.
    private static final String BASE = "http://swopenapi.seoul.go.kr/api/subway/";

    // v2.5: 연결/읽기 타임아웃을 여유 있게 늘림 (기존 5000/8000ms)
    public static final int CONNECT_TIMEOUT_MS = 8000;
    public static final int READ_TIMEOUT_MS = 10000;
    public static final String ACCEPT_JSON = "application/json";
    /** v2.5: XML 응답 API(서울 버스 등)용 — JSON 전용 Accept 헤더 충돌 방지. */
    public static final String ACCEPT_ANY = "*/*";
    /** 서울 버스 API 호스트: 443(https)이 막혀 있어 https 폴백을 시도하지 않는다. */
    public static final String SEOUL_BUS_HOST = "ws.bus.go.kr";

    public static class Arrival {
        public String subwayId = "";
        public String updnLine = "";
        public String trainLineNm = "";
        public String statnNm = "";
        public String bstatnNm = "";
        public String btrainNo = "";
        public String btrainSttus = "";
        public String arvlMsg2 = "";
        public String arvlMsg3 = "";
        public String arvlCd = "";
        public String barvlDt = "";
        public String recptnDt = "";

        public boolean isExpress() {
            return btrainSttus != null && (btrainSttus.contains("급행") || btrainSttus.contains("특급") || btrainSttus.contains("ITX"));
        }

        public String typeLabel() {
            if (btrainSttus == null || btrainSttus.isEmpty()) return "일반";
            return btrainSttus;
        }

        /** arvlMsg2의 "[N]번째 전역" 또는 "N번째 전역"에서 N을 꺼낸다 (없으면 0). */
        public int stationsBefore() {
            String m = arvlMsg2 == null ? "" : arvlMsg2;
            java.util.regex.Matcher mt = java.util.regex.Pattern.compile("\\[?(\\d+)\\]?\\s*번째\\s*전역").matcher(m);
            if (mt.find()) {
                try {
                    return Integer.parseInt(mt.group(1));
                } catch (Exception ignored) {
                }
            }
            return 0;
        }

        /** barvlDt(초) 기준 남은 분(올림). 없으면 0. */
        public int etaMinutes() {
            try {
                int sec = Integer.parseInt(barvlDt == null ? "" : barvlDt.trim());
                if (sec > 0) return (sec + 59) / 60;
            } catch (Exception ignored) {
            }
            return 0;
        }

        /**
         * 카드에 표시할 한 줄 요약: "곧 도착" · "약 3분 후 (2전역)" 등.
         * - barvlDt(초)가 있으면 그 값으로 분을 계산
         * - 없으면 N번째 전역 × 약 1.5분
         */
        public String arrivalSummary() {
            String msg = arvlMsg2 == null ? "" : arvlMsg2.trim();
            int before = stationsBefore();
            if (before <= 0 && (msg.contains("전역 도착") || msg.contains("전역 진입"))) before = 1;
            if (before <= 0) {
                if ("1".equals(arvlCd) || "0".equals(arvlCd) || msg.contains("도착") || msg.contains("진입")) {
                    return "곧 도착";
                }
                return msg.isEmpty() ? "도착 정보 없음" : msg;
            }
            int min = etaMinutes();
            if (min <= 0) min = (int) Math.ceil(before * 1.5);
            return "약 " + min + "분 후 (" + before + "전역)";
        }
    }

    public static class TrainPos {
        public String subwayId = "";
        public String statnNm = "";
        public String statnTnm = "";
        public String trainNo = "";
        public String updnLine = "";
        public String trainSttus = "";
        public String recptnDt = "";
        public String directAt = "";

        /** trainSttus: 0 진입, 1 도착, 2 출발, 3 전역출발 */
        public String statusLabel() {
            if ("0".equals(trainSttus)) return "진입";
            if ("1".equals(trainSttus)) return "도착";
            if ("2".equals(trainSttus)) return "출발";
            if ("3".equals(trainSttus)) return "전역출발";
            return "운행 중";
        }
    }

    public static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    /**
     * v2.5: 실패 원인을 보존하기 위해 시도할 스킴 후보를 계산한다.
     * - ws.bus.go.kr(서울 버스)은 443이 막혀 있으므로 http:// 원래 주소만 시도하고 https 폴백을 하지 않는다.
     * - 그 외 http:// 주소는 [http, https], https:// 주소는 [https, http] 순서로 시도한다.
     */
    public static String[] schemeCandidates(String urlStr) {
        if (urlStr == null || urlStr.isEmpty()) return new String[0];
        boolean http = urlStr.startsWith("http://");
        boolean https = urlStr.startsWith("https://");
        if (!http && !https) return new String[]{urlStr};
        if (isNoHttpsFallbackHost(urlStr)) return new String[]{urlStr};
        String alt = http ? "https://" + urlStr.substring(7) : "http://" + urlStr.substring(8);
        return new String[]{urlStr, alt};
    }

    static boolean isNoHttpsFallbackHost(String urlStr) {
        try {
            String host = new URL(urlStr).getHost();
            return host != null && host.toLowerCase(Locale.US).equals(SEOUL_BUS_HOST);
        } catch (Exception e) {
            return false;
        }
    }

    private static String schemeLabel(String url) {
        if (url == null) return "";
        if (url.startsWith("https://")) return "https";
        if (url.startsWith("http://")) return "http";
        return "";
    }

    static String safeMessage(IOException e) {
        if (e == null) return "";
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) m = e.getClass().getSimpleName();
        return m;
    }

    /**
     * v2.5: 첫 번째(원래 http://) 시도 오류와 두 번째(https:// 폴백) 시도 오류를 둘 다 보존해 문구로 만든다.
     * 예: "http 오류: ... / https 오류: ..."
     */
    public static String formatDualFailure(String firstUrl, IOException first, String secondUrl, IOException second) {
        String l1 = schemeLabel(firstUrl);
        String l2 = schemeLabel(secondUrl);
        String a = (l1.isEmpty() ? "" : l1 + " ") + "오류: " + safeMessage(first);
        String b = (l2.isEmpty() ? "" : l2 + " ") + "오류: " + safeMessage(second);
        return a + " / " + b;
    }

    /**
     * 인자로 받은 URL을 먼저 시도하고, 실패하면 반대 스킴(http↔https)으로 폴백한다.
     * v2.2: BASE가 http이므로 swopenapi는 http 먼저, 다른 https API는 https 먼저 시도된다.
     * v2.5: ws.bus.go.kr은 https 폴백 없이 http 오류를 그대로 보여 주고, 폴백을 시도한 경우에는
     *       원래 시도 오류와 폴백 오류를 함께 보여 준다(원인 덮어쓰기 방지).
     */
    public static String httpGet(String urlStr) throws IOException {
        return httpGet(urlStr, ACCEPT_JSON);
    }

    public static String httpGet(String urlStr, String accept) throws IOException {
        String[] urls = schemeCandidates(urlStr);
        IOException primaryErr = null;
        String primaryUrl = null;
        IOException fallbackErr = null;
        String fallbackUrl = null;
        int attempts = 0;
        for (String u : urls) {
            attempts++;
            HttpURLConnection conn = null;
            try {
                URL url = new URL(u);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Accept", accept == null ? ACCEPT_ANY : accept);
                int code = conn.getResponseCode();
                InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                String body = readAll(is);
                if (code >= 200 && code < 300) return body;
                throw new IOException("HTTP " + code + (body != null && !body.isEmpty() ? " · " + trim(body) : ""));
            } catch (IOException e) {
                if (primaryErr == null) {
                    primaryErr = e;
                    primaryUrl = u;
                } else {
                    fallbackErr = e;
                    fallbackUrl = u;
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (primaryErr == null) throw new IOException("network error");
        if (attempts > 1 && fallbackErr != null) {
            throw new IOException(formatDualFailure(primaryUrl, primaryErr, fallbackUrl, fallbackErr));
        }
        throw primaryErr;
    }

    public static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }

    private static String trim(String s) {
        String t = s.replace('\n', ' ').trim();
        return t.length() > 140 ? t.substring(0, 140) + "…" : t;
    }

    private static String apiStationName(String stationName) {
        if ("신촌(경의)".equals(stationName)) return "신촌(경의중앙선)";
        if ("양평(경의)".equals(stationName)) return "양평(경의중앙선)";
        if ("구리(별내)".equals(stationName)) return "구리";
        return stationName;
    }

    public static String arrivalsUrl(String key, String stationName) {
        return BASE + key.trim() + "/json/realtimeStationArrival/0/30/" + enc(apiStationName(stationName));
    }

    public static String positionsUrl(String key, String lineName) {
        return BASE + key.trim() + "/json/realtimePosition/0/80/" + enc(lineName);
    }

    public static List<Arrival> getArrivals(String key, String stationName) throws Exception {
        if (key == null || key.trim().isEmpty()) throw new IOException("서울 인증키가 비어 있습니다.");
        return parseArrivals(httpGet(arrivalsUrl(key, stationName)));
    }

    public static List<TrainPos> getPositions(String key, String lineName) throws Exception {
        if (key == null || key.trim().isEmpty()) throw new IOException("서울 인증키가 비어 있습니다.");
        return parsePositions(httpGet(positionsUrl(key, lineName)));
    }

    private static void checkError(JSONObject root) throws IOException {
        JSONObject err = root.optJSONObject("errorMessage");
        if (err != null) {
            String code = err.optString("code", "");
            String msg = err.optString("message", "");
            if (!code.startsWith("INFO-0")) {
                throw new IOException(msg.isEmpty() ? ("API 오류 " + code) : (msg + " (" + code + ")"));
            }
        }
    }

    public static List<Arrival> parseArrivals(String json) throws Exception {
        List<Arrival> list = new ArrayList<>();
        JSONObject root = new JSONObject(json);
        checkError(root);
        JSONArray arr = root.optJSONArray("realtimeArrivalList");
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Arrival a = new Arrival();
            a.subwayId = o.optString("subwayId", "");
            a.updnLine = o.optString("updnLine", "");
            a.trainLineNm = o.optString("trainLineNm", "");
            a.statnNm = o.optString("statnNm", "");
            a.bstatnNm = o.optString("bstatnNm", "");
            a.btrainNo = o.optString("btrainNo", "");
            a.btrainSttus = o.optString("btrainSttus", "");
            a.arvlMsg2 = o.optString("arvlMsg2", "");
            a.arvlMsg3 = o.optString("arvlMsg3", "");
            a.arvlCd = o.optString("arvlCd", "");
            a.barvlDt = o.optString("barvlDt", "");
            a.recptnDt = o.optString("recptnDt", "");
            list.add(a);
        }
        return list;
    }

    public static List<TrainPos> parsePositions(String json) throws Exception {
        List<TrainPos> list = new ArrayList<>();
        JSONObject root = new JSONObject(json);
        checkError(root);
        JSONArray arr = root.optJSONArray("realtimePositionList");
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            TrainPos t = new TrainPos();
            t.subwayId = o.optString("subwayId", "");
            t.statnNm = o.optString("statnNm", "");
            t.statnTnm = o.optString("statnTnm", "");
            t.trainNo = o.optString("trainNo", "");
            t.updnLine = o.optString("updnLine", "");
            t.trainSttus = o.optString("trainSttus", "");
            t.recptnDt = o.optString("recptnDt", "");
            t.directAt = o.optString("directAt", "");
            list.add(t);
        }
        return list;
    }

    /** 설정 화면 연결 테스트. 성공 시 "✅ …" 문자열 반환. */
    public static String testKey(String key) {
        if (key == null || key.trim().isEmpty()) return "❌ 인증키를 입력하세요.";
        try {
            List<Arrival> arr = getArrivals(key, "서울");
            return "✅ 연결 성공 · 서울역 실시간 도착정보 " + arr.size() + "건 수신";
        } catch (Exception e) {
            return "❌ 연결 실패 · " + e.getMessage();
        }
    }
}
