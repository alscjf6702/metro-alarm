package com.mincheol.metrobusalarm.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.mincheol.metrobusalarm.model.BusStop;
import com.mincheol.metrobusalarm.model.RoutePlan;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 현재 구성 중인 경로(draft), 즐겨찾기, 사용자가 직접 등록한 정류장 저장소. */
public class RouteStore {
    private static final String NAME = "metro_alarm_store";

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static RoutePlan loadDraft(Context c) {
        String json = sp(c).getString("draft_plan", "");
        RoutePlan p = RoutePlan.fromJson(json);
        return p == null ? new RoutePlan() : p;
    }

    public static void saveDraft(Context c, RoutePlan plan) {
        sp(c).edit().putString("draft_plan", plan == null ? "" : plan.toJsonString()).apply();
    }

    public static void clearDraft(Context c) {
        sp(c).edit().remove("draft_plan").apply();
    }

    public static List<RoutePlan> loadFavorites(Context c) {
        List<RoutePlan> list = new ArrayList<>();
        String raw = sp(c).getString("favorites", "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    RoutePlan p = RoutePlan.fromJson(o);
                    if (!p.legs.isEmpty()) list.add(p);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static void saveFavorites(Context c, List<RoutePlan> favs) {
        JSONArray arr = new JSONArray();
        for (RoutePlan p : favs) arr.put(p.toJson());
        sp(c).edit().putString("favorites", arr.toString()).apply();
    }

    public static void addFavorite(Context c, RoutePlan plan) {
        List<RoutePlan> favs = loadFavorites(c);
        if (plan.id == 0L) plan.id = System.currentTimeMillis();
        // 같은 이름이 있으면 교체
        for (int i = 0; i < favs.size(); i++) {
            if (favs.get(i).name.equals(plan.name)) {
                favs.remove(i);
                break;
            }
        }
        favs.add(0, plan);
        saveFavorites(c, favs);
    }

    public static void removeFavorite(Context c, long id) {
        List<RoutePlan> favs = loadFavorites(c);
        for (int i = 0; i < favs.size(); i++) {
            if (favs.get(i).id == id) {
                favs.remove(i);
                break;
            }
        }
        saveFavorites(c, favs);
    }

    /**
     * v2.5: 즐겨찾기 순서를 위(-1)/아래(+1)로 한 칸 이동하고 SharedPreferences 에 즉시 영구 저장한다.
     * 맨 위 ▲ / 맨 아래 ▼ 처럼 이동할 수 없으면 false (저장하지 않음).
     */
    public static boolean moveFavorite(Context c, long id, int delta) {
        List<RoutePlan> favs = loadFavorites(c);
        int idx = -1;
        for (int i = 0; i < favs.size(); i++) {
            if (favs.get(i).id == id) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return false;
        if (!com.mincheol.metrobusalarm.core.FavoriteOrder.swap(favs, idx, delta)) return false;
        saveFavorites(c, favs);
        return true;
    }

    public static List<BusStop> loadCustomStops(Context c) {
        List<BusStop> list = new ArrayList<>();
        String raw = sp(c).getString("custom_stops", "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(BusStop.fromJson(o));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static void addCustomStop(Context c, BusStop stop) {
        List<BusStop> list = loadCustomStops(c);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).name.equals(stop.name) && Math.abs(list.get(i).lat - stop.lat) < 1e-5) {
                list.remove(i);
                break;
            }
        }
        list.add(0, stop);
        JSONArray arr = new JSONArray();
        for (BusStop s : list) arr.put(s.toJson());
        sp(c).edit().putString("custom_stops", arr.toString()).apply();
    }
}
