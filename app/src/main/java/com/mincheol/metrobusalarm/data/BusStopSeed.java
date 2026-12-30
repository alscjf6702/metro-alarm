package com.mincheol.metrobusalarm.data;

import android.content.Context;

import com.mincheol.metrobusalarm.model.BusStop;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/** assets/bus_seed_stops.json 의 내장 버스 정류장 목록(병점·수원 일대 90곳) 로더. */
public final class BusStopSeed {

    private BusStopSeed() {
    }

    public static List<BusStop> load(Context context) {
        List<BusStop> out = new ArrayList<>();
        if (context == null) return out;
        try {
            InputStream is = context.getApplicationContext().getAssets().open("bus_seed_stops.json");
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            JSONObject root = new JSONObject(sb.toString());
            JSONArray arr = root.optJSONArray("stops");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    BusStop s = new BusStop("", o.optString("name"), o.optString("ref"), o.optString("area"),
                            o.optDouble("lat"), o.optDouble("lng"), "SEED");
                    out.add(s);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }
}
