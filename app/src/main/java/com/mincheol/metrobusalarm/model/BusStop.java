package com.mincheol.metrobusalarm.model;

import org.json.JSONException;
import org.json.JSONObject;

/** Bus stop (GBIS stationId / Seoul stId / manual / seed). */
public class BusStop {
    public String stationId = "";  // GBIS stationId(예: 200000078) 또는 서울 stId
    public String name = "";
    public String mobileNo = "";   // GBIS 정류소번호 / 서울 arsId
    public String regionName = "";
    public double lat = 0.0, lng = 0.0;
    public String source = "SEED"; // GBIS | SEOUL | SEED | MANUAL
    public double distanceMeters = -1;

    public BusStop() {
    }

    public BusStop(String stationId, String name, String mobileNo, String regionName,
                   double lat, double lng, String source) {
        this.stationId = stationId == null ? "" : stationId;
        this.name = name == null ? "" : name;
        this.mobileNo = mobileNo == null ? "" : mobileNo;
        this.regionName = regionName == null ? "" : regionName;
        this.lat = lat;
        this.lng = lng;
        this.source = source == null ? "SEED" : source;
    }

    public String subtitle() {
        StringBuilder sb = new StringBuilder();
        if (!stationId.isEmpty()) sb.append("ID ").append(stationId);
        if (!mobileNo.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("번호 ").append(mobileNo);
        }
        if (!regionName.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(regionName);
        }
        if (distanceMeters >= 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(Math.round(distanceMeters)).append("m");
        }
        String tagText;
        if ("GBIS".equals(source)) tagText = "경기";
        else if ("SEOUL".equals(source)) tagText = "서울";
        else if ("MANUAL".equals(source)) tagText = "직접 등록";
        else tagText = "기본 목록";
        if (sb.length() > 0) sb.append(" · ");
        sb.append(tagText);
        return sb.toString();
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("stationId", stationId);
            o.put("name", name);
            o.put("mobileNo", mobileNo);
            o.put("regionName", regionName);
            o.put("lat", lat);
            o.put("lng", lng);
            o.put("source", source);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static BusStop fromJson(JSONObject o) {
        BusStop s = new BusStop();
        s.stationId = o.optString("stationId", "");
        s.name = o.optString("name", "");
        s.mobileNo = o.optString("mobileNo", "");
        s.regionName = o.optString("regionName", "");
        s.lat = o.optDouble("lat", 0.0);
        s.lng = o.optDouble("lng", 0.0);
        s.source = o.optString("source", "SEED");
        return s;
    }
}
