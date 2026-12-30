package com.mincheol.metrobusalarm.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.mincheol.metrobusalarm.BuildConfig;

/** 앱 설정 (API 키·알림 시점·반경·이어폰 옵션). */
public class AppPrefs {
    private static final String NAME = "metro_alarm_prefs";
    private final SharedPreferences sp;

    public AppPrefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** 사용자가 설정 화면에서 직접 입력해 저장한 서울 키 (내장 키 fallback 없음). */
    public String getStoredSeoulKey() {
        return sp.getString("seoul_key", "").trim();
    }

    /**
     * 실제 사용할 서울 열린데이터광장 키 (v2.1):
     * 사용자가 저장한 키 우선, 없으면 빌드 시 환경변수로 주입된 기본 내장 키.
     */
    public String getSeoulKey() {
        return ApiKeyPolicy.resolveKey(getStoredSeoulKey(), BuildConfig.DEFAULT_SEOUL_SUBWAY_API_KEY);
    }

    public void setSeoulKey(String v) {
        sp.edit().putString("seoul_key", v == null ? "" : v.trim()).apply();
    }

    /** 사용자가 저장한 공공데이터포털 키 (내장 키 fallback 없음). */
    public String getStoredDataKey() {
        return sp.getString("data_key", "").trim();
    }

    /** 실제 사용할 공공데이터포털 키: 사용자 저장 키 우선, 없으면 빌드 내장 기본 키. */
    public String getDataKey() {
        return ApiKeyPolicy.resolveKey(getStoredDataKey(), BuildConfig.DEFAULT_PUBLIC_DATA_BUS_API_KEY);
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

    /**
     * 알람 진동 반복 여부 (v2.1부터 기본 OFF).
     * v2.0에서는 기본 ON + 무한 반복(repeat index 0)이라 '알람 끄기' 전까지 진동이 멈추지 않았다.
     * 기존 저장값(vibrate_repeat=true)이 남아 있어도 무시하도록 새 키를 쓴다.
     * 켜더라도 AudioAlertPlayer가 최대 2회로 제한해 자동 정지한다.
     */
    public boolean isRepeatVibrate() {
        return sp.getBoolean("vibrate_repeat_v21", false);
    }

    public void setRepeatVibrate(boolean v) {
        sp.edit().putBoolean("vibrate_repeat_v21", v).apply();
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
