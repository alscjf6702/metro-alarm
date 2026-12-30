package com.mincheol.metrobusalarm.net;

import com.mincheol.metrobusalarm.model.BusStop;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.IOException;
import java.io.StringReader;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 버스 실시간 API (공공데이터포털 인증키 1개로 사용)
 * - 경기도 GBIS: apis.data.go.kr/6410000/... (buslocationservice · busarrivalservice · busrouteservice · busstationservice)
 * - 서울시 버스: ws.bus.go.kr/api/rest/... (arrive · buspos · busRouteInfo · stationinfo) — XML 응답
 */
public class BusApi {
    private static final String GBIS = "https://apis.data.go.kr/6410000/";
    // v2.2: 서울 버스 API는 :443(https) 타임아웃, :80(http) 정상 XML 응답 (실측) → HTTP 사용
    // v2.5: XML 응답 API이므로 Accept 헤더는 */* 를 보내고(JSON 전용 Accept 충돌 방지),
    //       ws.bus.go.kr 은 SeoulSubwayApi.schemeCandidates 가 https(443) 폴백을 시도하지 않는다.
    private static final String SEOUL = "http://ws.bus.go.kr/api/rest/";

    public static class BusArrival {
        public String routeId = "";
        public String routeName = "";
        public String routeDestName = "";
        public String stationNm1 = "";
        public String flag = "";
        public String stationId = "";
        public int routeTypeCd = 13;
        public int staOrder = 0;
        public int predictTime1 = -1;
        public int predictTimeSec1 = -1;
        public int locationNo1 = -1;

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(routeName);
            if (predictTime1 >= 0) sb.append(" · ").append(predictTime1).append("분 후");
            else if (predictTimeSec1 >= 0) sb.append(" · ").append(predictTimeSec1 / 60).append("분 후");
            if (locationNo1 >= 0) sb.append(" · ").append(locationNo1).append("정류장 전");
            if (routeDestName != null && !routeDestName.isEmpty()) sb.append(" · ").append(routeDestName).append(" 방면");
            if ("STOP".equals(flag)) sb.append(" · 운행종료");
            return sb.toString();
        }
    }

    public static class RouteStation {
        public String stationId = "";
        public String stationName = "";
        public String mobileNo = "";
        public String regionName = "";
        public int stationSeq = 0;
        public double lat = 0.0, lng = 0.0;
        public String turnYn = "N";
    }

    public static class SeoulRoute {
        public String busRouteId = "";
        public String busRouteNm = "";
        public String busRouteAbrv = "";
        public String routeType = "";
    }

    public static class GbisRoute {
        public String routeId = "";
        public String routeName = "";
        public String startStationName = "";
        public String endStationName = "";
        public String regionName = "";
        public String routeTypeName = "";
        public int routeTypeCd = 13;
    }

    public static class SeoulArrival {
        public String arrmsg1 = "";
        public String arrmsg2 = "";
        public String stationNm1 = "";
        public String plainNo1 = "";
        public String vehId1 = "";
        public int traTime1 = -1;
        public int isArrive1 = 0;
        public int nstnOrd1 = 0;
        public int staOrd = 0;
    }

    /**
     * v2.5: 서울 버스 정류소(getStationByUid) 경유 노선별 실시간 도착 정보.
     * arrmsg1 예: "3분 20초후[2번째 전]", "곧 도착", "운행종료".
     */
    public static class SeoulStopArrival {
        public String rtNm = "";            // 노선번호 (예: 360)
        public String busRouteAbrv = "";     // 노선 약칭
        public String busRouteId = "";
        public String arrmsg1 = "";
        public String arrmsg2 = "";
        public String adirection = "";       // 방향
        public String firstTm = "";
        public String lastTm = "";
        public String term = "";             // 배차간격(분)
        public String routeType = "";
        public String stationNm1 = "";
        public String vehId1 = "";
        public String isArrive1 = "";
        public String staOrd = "";
        public String nextBus = "";

        public String routeLabel() {
            String n = rtNm == null ? "" : rtNm.trim();
            String a = busRouteAbrv == null ? "" : busRouteAbrv.trim();
            if (n.isEmpty()) n = a;
            if (n.isEmpty()) return "버스";
            return n.endsWith("번") ? n : n + "번";
        }

        /** 운행 여부 휴리스틱: 도착 메시지에 운행종료가 있거나 첫차/발차 전 표시인 경우. */
        public String statusLabel() {
            String m = arrmsg1 == null ? "" : arrmsg1.trim();
            if (m.contains("운행종료") || m.contains("운행 종료")) return "운행 종료";
            if (m.contains("출발대기")) return "운행 대기";
            return "운행 중";
        }
    }

    // ---------- 공통 유틸 ----------

    public static String encKey(String key) {
        try {
            String k = key == null ? "" : key.trim();
            if (k.contains("%")) return k; // 이미 인코딩된 키
            return URLEncoder.encode(k, "UTF-8");
        } catch (Exception e) {
            return key == null ? "" : key;
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    /** GBIS JSON: response.msgBody 안의 배열(또는 단일 항목)을 평탄한 JSONArray로 반환. */
    public static JSONArray gbisItems(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONObject response = root.optJSONObject("response");
        if (response == null) throw new IOException("응답 형식 오류");
        JSONObject header = response.optJSONObject("msgHeader");
        if (header != null) {
            int code = header.optInt("resultCode", 0);
            if (code != 0) {
                throw new IOException("공공데이터 오류 " + code + " " + header.optString("resultMessage", ""));
            }
        }
        JSONArray out = new JSONArray();
        JSONObject body = response.optJSONObject("msgBody");
        if (body == null) return out;
        Iterator<String> it = body.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = body.opt(k);
            if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                for (int i = 0; i < a.length(); i++) {
                    Object item = a.opt(i);
                    if (item instanceof JSONObject) out.put(item);
                }
            } else if (v instanceof JSONObject) {
                JSONObject jo = (JSONObject) v;
                if (jo.has("stationId") || jo.has("routeId") || jo.has("vehId") || jo.has("stationSeq")
                        || jo.has("predictTime1") || jo.has("locationNo1") || jo.has("routeName")) {
                    out.put(jo);
                } else {
                    // 한 단계 더 감싸진 배열 대응
                    Iterator<String> it2 = jo.keys();
                    while (it2.hasNext()) {
                        Object v2 = jo.opt(it2.next());
                        if (v2 instanceof JSONArray) {
                            JSONArray a = (JSONArray) v2;
                            for (int i = 0; i < a.length(); i++) {
                                Object item = a.opt(i);
                                if (item instanceof JSONObject) out.put(item);
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    // ---------- 경기도 GBIS ----------

    public static List<BusStop> searchGbisStations(String key, String keyword) throws Exception {
        String url = GBIS + "busstationservice/v2/getBusStationListv2?format=json&serviceKey=" + encKey(key)
                + "&keyword=" + enc(keyword);
        JSONArray arr = gbisItems(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<BusStop> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            BusStop s = new BusStop(
                    o.optString("stationId", ""),
                    o.optString("stationName", ""),
                    o.optString("mobileNo", ""),
                    o.optString("regionName", ""),
                    o.optDouble("y", 0.0),
                    o.optDouble("x", 0.0),
                    "GBIS");
            s.distanceMeters = o.optDouble("distance", -1);
            list.add(s);
        }
        return list;
    }

    public static List<BusStop> getGbisAround(String key, double lat, double lng) throws Exception {
        String url = GBIS + "busstationservice/v2/getBusStationAroundListv2?format=json&serviceKey=" + encKey(key)
                + "&x=" + lng + "&y=" + lat;
        JSONArray arr = gbisItems(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<BusStop> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            BusStop s = new BusStop(
                    o.optString("stationId", ""),
                    o.optString("stationName", ""),
                    o.optString("mobileNo", ""),
                    o.optString("regionName", ""),
                    o.optDouble("y", 0.0),
                    o.optDouble("x", 0.0),
                    "GBIS");
            s.distanceMeters = o.optDouble("distance", -1);
            list.add(s);
        }
        return list;
    }

    public static List<BusArrival> getGbisArrivals(String key, String stationId) throws Exception {
        String url = GBIS + "busarrivalservice/v2/getBusArrivalListv2?format=json&serviceKey=" + encKey(key)
                + "&stationId=" + enc(stationId);
        JSONArray arr = gbisItems(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<BusArrival> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) list.add(parseGbisArrival(o));
        }
        return list;
    }

    public static BusArrival getGbisArrivalItem(String key, String stationId, String routeId, int staOrder) throws Exception {
        String url = GBIS + "busarrivalservice/v2/getBusArrivalItemv2?format=json&serviceKey=" + encKey(key)
                + "&stationId=" + enc(stationId) + "&routeId=" + enc(routeId) + "&staOrder=" + staOrder;
        JSONArray arr = gbisItems(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        if (arr.length() == 0) return null;
        return parseGbisArrival(arr.optJSONObject(0));
    }

    private static BusArrival parseGbisArrival(JSONObject o) {
        BusArrival a = new BusArrival();
        a.routeId = o.optString("routeId", "");
        a.routeName = o.optString("routeName", "");
        a.routeDestName = o.optString("routeDestName", "");
        a.stationNm1 = o.optString("stationNm1", "");
        a.flag = o.optString("flag", "");
        a.stationId = o.optString("stationId", "");
        a.routeTypeCd = o.optInt("routeTypeCd", 13);
        a.staOrder = o.optInt("staOrder", 0);
        a.predictTime1 = o.optInt("predictTime1", -1);
        a.predictTimeSec1 = o.optInt("predictTimeSec1", -1);
        a.locationNo1 = o.optInt("locationNo1", -1);
        return a;
    }

    /** 경기도 노선번호 목록조회 (getBusRouteListv2). */
    public static List<GbisRoute> searchGbisRoutes(String key, String keyword) throws Exception {
        String url = GBIS + "busrouteservice/v2/getBusRouteListv2?format=json&serviceKey=" + encKey(key)
                + "&keyword=" + enc(keyword);
        JSONArray arr = gbisItems(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<GbisRoute> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            GbisRoute r = new GbisRoute();
            r.routeId = o.optString("routeId", "");
            r.routeName = o.optString("routeName", "");
            r.routeTypeCd = o.optInt("routeTypeCd", 13);
            r.routeTypeName = o.optString("routeTypeName", "");
            r.startStationName = o.optString("startStationName", "");
            r.endStationName = o.optString("endStationName", "");
            r.regionName = o.optString("regionName", "");
            list.add(r);
        }
        return list;
    }

    public static List<RouteStation> getGbisRouteStations(String key, String routeId) throws Exception {
        String url = GBIS + "busrouteservice/v2/getBusRouteStationListv2?format=json&serviceKey=" + encKey(key)
                + "&routeId=" + enc(routeId);
        JSONArray arr = gbisItems(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<RouteStation> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            RouteStation r = new RouteStation();
            r.stationId = o.optString("stationId", "");
            r.stationName = o.optString("stationName", "");
            r.mobileNo = o.optString("mobileNo", "");
            r.regionName = o.optString("regionName", "");
            r.stationSeq = o.optInt("stationSeq", 0);
            r.lat = o.optDouble("y", 0.0);
            r.lng = o.optDouble("x", 0.0);
            r.turnYn = o.optString("turnYn", "N");
            list.add(r);
        }
        return list;
    }

    // ---------- 서울시 버스 (XML) ----------

    private static List<Map<String, String>> parseSeoulXml(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        Document doc = f.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        Element root = doc.getDocumentElement();
        NodeList cd = root.getElementsByTagName("headerCd");
        if (cd.getLength() > 0) {
            String code = cd.item(0).getTextContent().trim();
            if (!"0".equals(code)) {
                NodeList msg = root.getElementsByTagName("headerMsg");
                String m = msg.getLength() > 0 ? msg.item(0).getTextContent().trim() : "";
                throw new IOException("서울버스 API 오류 " + code + " " + m);
            }
        }
        List<Map<String, String>> out = new ArrayList<>();
        NodeList items = root.getElementsByTagName("itemList");
        for (int i = 0; i < items.getLength(); i++) {
            Node item = items.item(i);
            if (item.getNodeType() != Node.ELEMENT_NODE) continue;
            Map<String, String> m = new HashMap<>();
            NodeList children = item.getChildNodes();
            for (int k = 0; k < children.getLength(); k++) {
                Node c = children.item(k);
                if (c.getNodeType() == Node.ELEMENT_NODE) {
                    m.put(c.getNodeName(), c.getTextContent().trim());
                }
            }
            out.add(m);
        }
        return out;
    }

    public static List<BusStop> searchSeoulStations(String key, String name) throws Exception {
        String url = SEOUL + "stationinfo/getStationByName?serviceKey=" + encKey(key) + "&stSrch=" + enc(name);
        List<Map<String, String>> items = parseSeoulXml(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<BusStop> list = new ArrayList<>();
        for (Map<String, String> m : items) {
            // 서울 버스 API: tmX = 경도, tmY = 위도
            BusStop s = new BusStop(
                    get(m, "stId"),
                    get(m, "stNm"),
                    get(m, "arsId"),
                    "서울",
                    parseDouble(get(m, "tmY")),
                    parseDouble(get(m, "tmX")),
                    "SEOUL");
            list.add(s);
        }
        return list;
    }

    /** 서울 버스 정류소 위치 기반 검색 (v2.3 지도: 현재 위치·지도 중심 주변 정류장). */
    public static List<BusStop> getSeoulAround(String key, double lat, double lng, int radiusMeters) throws Exception {
        String url = SEOUL + "stationinfo/getStationByPos?serviceKey=" + encKey(key)
                + "&tmX=" + lng + "&tmY=" + lat + "&radius=" + radiusMeters;
        List<Map<String, String>> items = parseSeoulXml(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<BusStop> list = new ArrayList<>();
        for (Map<String, String> m : items) {
            // 서울 버스 API: tmX = 경도, tmY = 위도
            BusStop s = new BusStop(
                    get(m, "stId"),
                    get(m, "stNm"),
                    get(m, "arsId"),
                    "서울",
                    parseDouble(get(m, "tmY")),
                    parseDouble(get(m, "tmX")),
                    "SEOUL");
            if (s.lat != 0.0 && s.lng != 0.0) list.add(s);
        }
        return list;
    }

    public static List<SeoulRoute> searchSeoulRoutes(String key, String routeName) throws Exception {
        String url = SEOUL + "busRouteInfo/getBusRouteList?serviceKey=" + encKey(key) + "&strSrch=" + enc(routeName);
        List<Map<String, String>> items = parseSeoulXml(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<SeoulRoute> list = new ArrayList<>();
        for (Map<String, String> m : items) {
            SeoulRoute r = new SeoulRoute();
            r.busRouteId = get(m, "busRouteId");
            r.busRouteNm = get(m, "busRouteNm");
            r.busRouteAbrv = get(m, "busRouteAbrv");
            r.routeType = get(m, "routeType");
            list.add(r);
        }
        return list;
    }

    public static List<RouteStation> getSeoulRouteStations(String key, String busRouteId) throws Exception {
        String url = SEOUL + "busRouteInfo/getStaionByRoute?serviceKey=" + encKey(key) + "&busRouteId=" + enc(busRouteId);
        List<Map<String, String>> items = parseSeoulXml(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        List<RouteStation> list = new ArrayList<>();
        for (Map<String, String> m : items) {
            RouteStation r = new RouteStation();
            r.stationId = get(m, "station");
            r.stationName = get(m, "stationNm");
            r.mobileNo = get(m, "stationNo");
            r.regionName = get(m, "direction");
            r.stationSeq = (int) parseDouble(get(m, "seq"));
            r.lng = parseDouble(get(m, "gpsX"));
            r.lat = parseDouble(get(m, "gpsY"));
            r.turnYn = get(m, "transYn");
            list.add(r);
        }
        return list;
    }

    public static SeoulArrival getSeoulArrival(String key, String stId, String busRouteId, int ord) throws Exception {
        String url = SEOUL + "arrive/getArrInfoByRoute?serviceKey=" + encKey(key) + "&stId=" + enc(stId)
                + "&busRouteId=" + enc(busRouteId) + "&ord=" + ord;
        List<Map<String, String>> items = parseSeoulXml(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
        if (items.isEmpty()) return null;
        Map<String, String> m = items.get(0);
        SeoulArrival a = new SeoulArrival();
        a.arrmsg1 = get(m, "arrmsg1");
        a.arrmsg2 = get(m, "arrmsg2");
        a.stationNm1 = get(m, "stationNm1");
        a.plainNo1 = get(m, "plainNo1");
        a.vehId1 = get(m, "vehId1");
        a.traTime1 = (int) parseDouble(get(m, "traTime1"));
        a.isArrive1 = (int) parseDouble(get(m, "isArrive1"));
        a.nstnOrd1 = (int) parseDouble(get(m, "nstnOrd1"));
        a.staOrd = (int) parseDouble(get(m, "staOrd"));
        return a;
    }

    /** v2.5: 서울 버스 정류소(ARS 번호) 경유 노선별 실시간 도착 정보 (stationinfo/getStationByUid). */
    public static List<SeoulStopArrival> getSeoulArrivals(String key, String arsId) throws Exception {
        if (arsId == null || arsId.trim().isEmpty()) throw new IOException("서울 정류소 번호(ARS)가 비어 있습니다.");
        String url = SEOUL + "stationinfo/getStationByUid?serviceKey=" + encKey(key) + "&arsId=" + enc(arsId.trim());
        return parseSeoulStopArrivalsXml(SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
    }

    /** v2.5: getStationByUid XML → SeoulStopArrival 목록 (단위 테스트 가능한 공개 파서). */
    public static List<SeoulStopArrival> parseSeoulStopArrivalsXml(String xml) throws Exception {
        List<Map<String, String>> items = parseSeoulXml(xml);
        List<SeoulStopArrival> out = new ArrayList<>();
        for (Map<String, String> m : items) {
            SeoulStopArrival a = new SeoulStopArrival();
            a.rtNm = get(m, "rtNm");
            a.busRouteAbrv = get(m, "busRouteAbrv");
            a.busRouteId = get(m, "busRouteId");
            a.arrmsg1 = get(m, "arrmsg1");
            a.arrmsg2 = get(m, "arrmsg2");
            a.adirection = get(m, "adirection");
            a.firstTm = get(m, "firstTm");
            a.lastTm = get(m, "lastTm");
            a.term = get(m, "term");
            a.routeType = get(m, "routeType");
            a.stationNm1 = get(m, "stationNm1");
            a.vehId1 = get(m, "vehId1");
            a.isArrive1 = get(m, "isArrive1");
            a.staOrd = get(m, "staOrd");
            a.nextBus = get(m, "nextBus");
            out.add(a);
        }
        return out;
    }

    private static String get(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? "" : v;
    }

    private static double parseDouble(String s) {
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0.0;
        }
    }

    /** 설정 화면 연결 테스트: 경기도 GBIS + 서울 버스 각각 확인. */
    public static String testKey(String key) {
        if (key == null || key.trim().isEmpty()) return "❌ 인증키를 입력하세요.";
        StringBuilder sb = new StringBuilder();
        try {
            List<BusStop> g = searchGbisStations(key, "병점");
            sb.append("✅ 경기도 GBIS 연결 성공 · '병점' 정류장 ").append(g.size()).append("건");
        } catch (Exception e) {
            sb.append("❌ 경기도 GBIS 실패 · ").append(e.getMessage());
        }
        sb.append("\n");
        try {
            List<BusStop> s = searchSeoulStations(key, "병점");
            sb.append("✅ 서울 버스 연결 성공 · '병점' 정류장 ").append(s.size()).append("건");
        } catch (Exception e) {
            sb.append("⚠️ 서울 버스 실패 · ").append(e.getMessage());
        }
        return sb.toString();
    }
}
