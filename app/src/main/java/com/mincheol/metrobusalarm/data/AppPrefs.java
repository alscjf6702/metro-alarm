package com.mincheol.metrobusalarm.data;

import android.content.Context;
import android.content.SharedPreferences;

/** 앱 설정 (API 키·알림 시점·반경·이어폰 옵션). */
public class AppPrefs {
    private static final String NAME = "metro_alarm_prefs";
    private final SharedPreferences sp;

    public AppPrefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public String getSeoulKey() {
        return sp.getString("seoul_key", "").trim();
    }

    public void setSeoulKey(String v) {
        sp.edit().putString("seoul_key", v == null ? "" : v.trim()).apply();
    }

    public String getDataKey() {
        return sp.getString("data_key", "").trim();
    }

    public void setDataKey(String v) {
        sp.edit().putString("data_key", v == null ? "" : v.trim()).apply();
    }

    public int getTransferThreshold() {
        return clamp(sp.getInt("transfer_threshold", 1), 1, 3);
    }

    public void setTransferThreshold(int v) {
        sp.edit().putInt("transfer_threshold", clamp(v, 1, 3)).apply();
    }

    public int getDestThreshold() {
        return clamp(sp.getInt("dest_threshold", 1), 1, 3);
    }

    public void setDestThreshold(int v) {
        sp.edit().putInt("dest_threshold", clamp(v, 1, 3)).apply();
    }

    public boolean isTtsEnabled() {
        return sp.getBoolean("tts_on", true);
    }

    public void setTtsEnabled(boolean v) {
        sp.edit().putBoolean("tts_on", v).apply();
    }

    public boolean isRepeatVibrate() {
        return sp.getBoolean("vibrate_repeat", true);
    }

    public void setRepeatVibrate(boolean v) {
        sp.edit().putBoolean("vibrate_repeat", v).apply();
    }

    public boolean isSoundWithoutEarphones() {
        return sp.getBoolean("sound_no_earphone", true);
    }

    public void setSoundWithoutEarphones(boolean v) {
        sp.edit().putBoolean("sound_no_earphone", v).apply();
    }

    public boolean isAutoNextLeg() {
        return sp.getBoolean("auto_next", false);
    }

    public void setAutoNextLeg(boolean v) {
        sp.edit().putBoolean("auto_next", v).apply();
    }

    public int getSubwayRadius() {
        return sp.getInt("subway_radius", 400);
    }

    public void setSubwayRadius(int v) {
        sp.edit().putInt("subway_radius", v).apply();
    }

    public int getBusRadius() {
        return sp.getInt("bus_radius", 200);
    }

    public void setBusRadius(int v) {
        sp.edit().putInt("bus_radius", v).apply();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
