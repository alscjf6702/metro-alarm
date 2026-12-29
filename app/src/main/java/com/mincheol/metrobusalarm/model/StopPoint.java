package com.mincheol.metrobusalarm.model;

import org.json.JSONException;
import org.json.JSONObject;

/** One stop (subway station or bus stop) on a leg, in travel order. */
public class StopPoint {
    public String name = "";
    public double lat = 0.0;
    public double lng = 0.0;
    public String id = "";
    public boolean express = false;

    public StopPoint() {
    }

    public StopPoint(String name, double lat, double lng, String id) {
        this.name = name;
        this.lat = lat;
        this.lng = lng;
        this.id = id == null ? "" : id;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("lat", lat);
            o.put("lng", lng);
            o.put("id", id == null ? "" : id);
            o.put("express", express);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static StopPoint fromJson(JSONObject o) {
        StopPoint s = new StopPoint();
        s.name = o.optString("name", "");
        s.lat = o.optDouble("lat", 0.0);
        s.lng = o.optDouble("lng", 0.0);
        s.id = o.optString("id", "");
        s.express = o.optBoolean("express", false);
        return s;
    }
}
