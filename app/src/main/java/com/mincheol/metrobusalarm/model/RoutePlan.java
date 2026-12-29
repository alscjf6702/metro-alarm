package com.mincheol.metrobusalarm.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A complete trip: ordered legs (bus and/or subway), optionally named as a favorite. */
public class RoutePlan {
    public long id = 0L;
    public String name = "";
    public List<RouteLeg> legs = new ArrayList<>();

    public RoutePlan() {
    }

    public RoutePlan(String name, List<RouteLeg> legs) {
        this.name = name == null ? "" : name;
        this.legs = new ArrayList<>(legs);
        this.id = System.currentTimeMillis();
    }

    public String summary() {
        if (legs.isEmpty()) return "";
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < legs.size(); i++) {
            if (i > 0) lines.append(" → ");
            lines.append(legs.get(i).lineLabel());
        }
        if (legs.size() == 1) {
            RouteLeg l = legs.get(0);
            return l.lineLabel() + "  " + l.fromName + " → " + l.toName;
        }
        return legs.get(0).fromName + " → " + legs.get(legs.size() - 1).toName + "\n" + lines;
    }

    public String shortTitle() {
        if (legs.isEmpty()) return name.isEmpty() ? "경로" : name;
        RouteLeg f = legs.get(0);
        RouteLeg l = legs.get(legs.size() - 1);
        if (legs.size() == 1) return f.lineLabel() + " · " + f.fromName + " → " + f.toName;
        return f.fromName + " → " + l.toName + " (" + legs.size() + "구간)";
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            JSONArray arr = new JSONArray();
            for (RouteLeg l : legs) arr.put(l.toJson());
            o.put("legs", arr);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static RoutePlan fromJson(JSONObject o) {
        RoutePlan p = new RoutePlan();
        p.id = o.optLong("id", 0L);
        p.name = o.optString("name", "");
        JSONArray arr = o.optJSONArray("legs");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject lo = arr.optJSONObject(i);
                if (lo != null) p.legs.add(RouteLeg.fromJson(lo));
            }
        }
        return p;
    }

    public static RoutePlan fromJson(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            return fromJson(new JSONObject(json));
        } catch (Exception e) {
            return null;
        }
    }

    public String toJsonString() {
        return toJson().toString();
    }
}
