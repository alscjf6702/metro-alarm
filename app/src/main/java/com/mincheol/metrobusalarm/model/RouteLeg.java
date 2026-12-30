package com.mincheol.metrobusalarm.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** One leg of a plan: either a subway ride on one line or a bus ride on one route. */
public class RouteLeg {
    public static final String TYPE_SUBWAY = "subway";
    public static final String TYPE_BUS = "bus";

    public String type = TYPE_SUBWAY;
    public String lineId = "";
    public String lineName = "";
    public String lineColor = "#5B8DEF";
    public String routeName = "";   // bus route number/name
    public String routeId = "";     // GBIS routeId or Seoul busRouteId
    public String routeSource = ""; // "GBIS" | "SEOUL" | "MANUAL"
    public int subwayId = 0;        // 서울 열린데이터광장 subwayId (1001..)
    public String apiLineName = ""; // realtimePosition 호선명 (예: 1호선)

    public String fromName = "";
    public String toName = "";
    public double fromLat = 0.0, fromLng = 0.0, toLat = 0.0, toLng = 0.0;
    public String fromId = "";      // 정류장 ID / 역 ID
    public String toId = "";
    public int staOrder = 0;        // bus: 하차 정류장의 노선 내 순번 (GBIS staOrder / Seoul ord)
    public int boardOrder = 0;      // bus: 승차 정류장 순번
    public String dir = "";         // 방면 표시 (예: "서울 방면")

    public List<StopPoint> stops = new ArrayList<>();

    public boolean isBus() {
        return TYPE_BUS.equals(type);
    }

    public int alightIndex() {
        return Math.max(0, stops.size() - 1);
    }

    public int stopsBetween() {
        return Math.max(0, stops.size() - 1);
    }

    /** Human readable line label, e.g. "1호선" or "1000번 버스". */
    public String lineLabel() {
        if (isBus()) {
            if (routeName == null || routeName.isEmpty()) return "버스";
            return routeName.endsWith("번") ? routeName + " 버스" : routeName + "번 버스";
        }
        return lineName;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("type", type);
            o.put("lineId", lineId);
            o.put("lineName", lineName);
            o.put("lineColor", lineColor);
            o.put("routeName", routeName);
            o.put("routeId", routeId);
            o.put("routeSource", routeSource);
            o.put("subwayId", subwayId);
            o.put("apiLineName", apiLineName);
            o.put("fromName", fromName);
            o.put("toName", toName);
            o.put("fromLat", fromLat);
            o.put("fromLng", fromLng);
            o.put("toLat", toLat);
            o.put("toLng", toLng);
            o.put("fromId", fromId);
            o.put("toId", toId);
            o.put("staOrder", staOrder);
            o.put("boardOrder", boardOrder);
            o.put("dir", dir);
            JSONArray arr = new JSONArray();
            for (StopPoint s : stops) arr.put(s.toJson());
            o.put("stops", arr);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static RouteLeg fromJson(JSONObject o) {
        RouteLeg l = new RouteLeg();
        l.type = o.optString("type", TYPE_SUBWAY);
        l.lineId = o.optString("lineId", "");
        l.lineName = o.optString("lineName", "");
        l.lineColor = o.optString("lineColor", "#5B8DEF");
        l.routeName = o.optString("routeName", "");
        l.routeId = o.optString("routeId", "");
        l.routeSource = o.optString("routeSource", "");
        l.subwayId = o.optInt("subwayId", 0);
        l.apiLineName = o.optString("apiLineName", "");
        l.fromName = o.optString("fromName", "");
        l.toName = o.optString("toName", "");
        l.fromLat = o.optDouble("fromLat", 0.0);
        l.fromLng = o.optDouble("fromLng", 0.0);
        l.toLat = o.optDouble("toLat", 0.0);
        l.toLng = o.optDouble("toLng", 0.0);
        l.fromId = o.optString("fromId", "");
        l.toId = o.optString("toId", "");
        l.staOrder = o.optInt("staOrder", 0);
        l.boardOrder = o.optInt("boardOrder", 0);
        l.dir = o.optString("dir", "");
        l.stops = new ArrayList<>();
        JSONArray arr = o.optJSONArray("stops");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject so = arr.optJSONObject(i);
                if (so != null) l.stops.add(StopPoint.fromJson(so));
            }
        }
        return l;
    }
}
