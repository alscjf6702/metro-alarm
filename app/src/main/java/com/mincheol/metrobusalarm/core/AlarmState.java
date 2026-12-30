package com.mincheol.metrobusalarm.core;

import com.mincheol.metrobusalarm.model.RoutePlan;

/** 서비스 ↔ 화면 사이의 읽기용 공유 상태 (1초 폴링으로 갱신). */
public class AlarmState {
    public static volatile boolean running = false;
    public static volatile int legIndex = 0;
    public static volatile int legCount = 0;
    public static volatile String title = "";
    public static volatile String status = "";
    public static volatile String live = "";
    public static volatile boolean alarming = false;

    // ---------- v2.2: 내 열차 · 위치 매칭 · 남은 시간 ----------
    /** 현재 감시 중인 경로 (내 열차 노선도 하이라이트용). */
    public static volatile RoutePlan plan = null;
    /** 상단 배너/내 열차 화면: "현재 위치 반영: 1호선 영등포역 → 병점역 (남은 12역)" */
    public static volatile String matchText = "";
    /** "환승역까지 약 N분 (X정거장)" / "환승 완료" / "" */
    public static volatile String etaTransfer = "";
    /** "도착역까지 약 M분 (Y정거장)" */
    public static volatile String etaDest = "";
    /** 현재 추적 구간에서 자동 매칭된 역 인덱스 (0부터) */
    public static volatile int curStopIndex = 0;
    /** "현재 위치: 1호선 영등포역 → 신도림 방향 이동 중" */
    public static volatile String trainPosText = "";
    /** 노선도 위 내 열차 마커 좌표 (서울 실시간 열차 위치 API + GPS 하이브리드) */
    public static volatile boolean myTrainActive = false;
    public static volatile double myTrainLat = 0.0;
    public static volatile double myTrainLng = 0.0;

    // ---------- v2.7: 도착역 도착 알림 · 10초 무동작 자동 종료 ----------
    /** 도착역 도착 알림(또는 환승역 도착 안내)이 표시 중인지 */
    public static volatile boolean arrivalActive = false;
    /** "병점역 도착 · 내리세요" */
    public static volatile String arrivalTitle = "";
    /** "⏳ 8초 후 자동 종료 · 움직이면 다시 10초" (환승역 도착 알림은 안내 문구) */
    public static volatile String arrivalDetail = "";
    /** 자동 종료까지 남은 초 (카운트다운이 없는 환승역 도착 알림은 -1) */
    public static volatile int arrivalCountdownSec = -1;
}
