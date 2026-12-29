package com.mincheol.metrobusalarm.core;

/** 서비스 ↔ 화면 사이의 읽기용 공유 상태 (1초 폴링으로 갱신). */
public class AlarmState {
    public static volatile boolean running = false;
    public static volatile int legIndex = 0;
    public static volatile int legCount = 0;
    public static volatile String title = "";
    public static volatile String status = "";
    public static volatile String live = "";
    public static volatile boolean alarming = false;
}
