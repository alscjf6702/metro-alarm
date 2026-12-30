package com.mincheol.metrobusalarm.core;

import com.mincheol.metrobusalarm.model.RouteLeg;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * v2.2: 현재 위치(자동 매칭된 역/진행률) 기준으로 환승역·도착역까지 남은 시간을 계산하는 순수 자바 클래스.
 *
 * - 남은 정거장 수 × 노선별 평균 역간 소요시간
 *     · 일반 지하철: 역간 2분(120초)
 *     · 급행 지하철: 역간 1.75분(105초) — 급행/일반 구분
 *     · 버스: 정류장간 1분(60초)
 * - 환승 도보 여유: 3분 30초(210초) — 현재 구간이 마지막이 아니면 도착역 시간에 포함
 * - 이미 환승역을 지난 구간(legIndex > 0)이면 환승 카운트다운 대신 "환승 완료"를 안내한다.
 */
public final class EtaCalculator {
    public static final int NORMAL_SEC_PER_STOP = 120;
    public static final int EXPRESS_SEC_PER_STOP = 105;
    public static final int BUS_SEC_PER_STOP = 60;
    public static final int TRANSFER_WALK_SEC = 210;

    private EtaCalculator() {
    }

    public static class Eta {
        public boolean valid = false;
        public boolean hasTransfer = false;     // 현재 구간이 마지막 구간이 아니면 앞으로 환승 있음
        public boolean transferPassed = false;  // 이미 환승을 마친 구간(legIndex > 0)
        public int transferStops = 0;           // 환승역까지 남은 정거장 수
        public int transferMinutes = 0;
        public int destStops = 0;               // 도착역까지 남은 정거장 수(환승 이후 구간 포함)
        public int destMinutes = 0;
        public boolean express = false;
    }

    public static int secPerStop(RouteLeg leg, boolean express) {
        if (leg != null && leg.isBus()) return BUS_SEC_PER_STOP;
        return express ? EXPRESS_SEC_PER_STOP : NORMAL_SEC_PER_STOP;
    }

    /**
     * @param legs       전체 경로 구간
     * @param legIndex   현재 추적 중인 구간 인덱스
     * @param stopIndex  현재 구간에서 현재 위치(자동 매칭된 역) 인덱스
     * @param express    현재 탑승한 열차가 급행인지
     */
    public static Eta calculate(List<RouteLeg> legs, int legIndex, int stopIndex, boolean express) {
        Eta e = new Eta();
        if (legs == null || legIndex < 0 || legIndex >= legs.size()) return e;
        RouteLeg leg = legs.get(legIndex);
        if (leg == null || leg.stops == null || leg.stops.size() < 2) return e;
        int last = leg.stops.size() - 1;
        int idx = Math.max(0, Math.min(last, stopIndex));

        e.valid = true;
        e.express = express && !leg.isBus();
        e.hasTransfer = legIndex < legs.size() - 1;
        e.transferPassed = legIndex > 0;

        int remainCur = last - idx;
        int secPer = secPerStop(leg, e.express);
        e.transferStops = remainCur;
        e.transferMinutes = minutes(remainCur * secPer);

        if (!e.hasTransfer) {
            e.destStops = remainCur;
            e.destMinutes = e.transferMinutes;
            return e;
        }
        int totalSec = remainCur * secPer + TRANSFER_WALK_SEC;
        int extraStops = 0;
        for (int i = legIndex + 1; i < legs.size(); i++) {
            RouteLeg nl = legs.get(i);
            if (nl == null || nl.stops == null) continue;
            int n = Math.max(0, nl.stops.size() - 1);
            extraStops += n;
            totalSec += n * secPerStop(nl, false);
        }
        e.destStops = remainCur + extraStops;
        e.destMinutes = minutes(totalSec);
        return e;
    }

    /** 초 → 분 (올림, 0초는 0분). */
    public static int minutes(int seconds) {
        if (seconds <= 0) return 0;
        return (seconds + 59) / 60;
    }

    /** "환승역까지 약 N분 (X정거장)" · 지나온 구간이면 "환승 완료" · 환승 없으면 "" */
    public static String transferText(Eta e, RouteLeg curLeg) {
        if (e == null || !e.valid) return "";
        boolean bus = curLeg != null && curLeg.isBus();
        String unit = bus ? "정류장" : "정거장";
        if (e.transferPassed && !e.hasTransfer) return "환승 완료";
        if (!e.hasTransfer) return "";
        if (e.transferStops <= 0) return (bus ? "환승 정류장" : "환승역") + " 도착 · 곧 갈아타세요";
        return (bus ? "환승 정류장" : "환승역") + "까지 약 " + e.transferMinutes + "분 ("
                + e.transferStops + unit + ")";
    }

    /** "도착역까지 약 M분 (Y정거장)" */
    public static String destText(Eta e, RouteLeg curLeg) {
        if (e == null || !e.valid) return "";
        boolean bus = curLeg != null && curLeg.isBus();
        String unit = bus ? "정류장" : "정거장";
        String target = bus ? "도착 정류장" : "도착역";
        if (e.destStops <= 0) return target + " 도착";
        return target + "까지 약 " + e.destMinutes + "분 (" + e.destStops + unit + ")";
    }

    // ================= v2.4: 실시간 기준 도착 예정 시각 =================
    //
    // 공식 시간표 API(openapi.seoul.go.kr:8088)는 아직 앱에서 호출하지 않는다.
    // 대신 지금 화면에 보이는 "남은 시간(약 N분)"을 기준 시각(anchor)에 더해 "19:56 도착 예정" 처럼
    // 도착 예정 시각을 함께 보여 준다. 기준 시각은 서비스가 기준 역이 바뀔 때만 갱신하므로
    // 열차가 역에 정차해 있는 동안 예정 시각이 1분씩 밀리지 않는다.

    /** 현재 시각(nowMs) + 남은 분(minutes) → "HH:mm" (24시간제, 기기 기본 시간대). 불가능한 값이면 "". */
    public static String arrivalClock(long nowMs, int minutes) {
        return arrivalClock(nowMs, minutes, null);
    }

    /** 시간대를 지정해 계산하는 버전(테스트·결정성용). tz가 null이면 기기 기본 시간대. */
    public static String arrivalClock(long nowMs, int minutes, TimeZone tz) {
        if (nowMs <= 0L || minutes <= 0) return "";
        Calendar cal = Calendar.getInstance(tz == null ? TimeZone.getDefault() : tz, Locale.KOREA);
        cal.setTimeInMillis(nowMs + minutes * 60000L);
        return String.format(Locale.US, "%02d:%02d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
    }

    /**
     * 남은 시간 문구 뒤에 도착 예정 시각을 붙인다.
     * 예: "도착역까지 약 18분 (9정거장)" → "도착역까지 약 18분 (9정거장) · 19:56 도착 예정"
     * 이미 "도착 예정"이 들어 있거나 분이 0 이하이면 원문 그대로 돌려준다(중복·이상값 방어).
     */
    public static String withArrival(String etaText, long nowMs, int minutes) {
        String base = etaText == null ? "" : etaText.trim();
        if (base.isEmpty() || base.contains("도착 예정")) return base;
        String clock = arrivalClock(nowMs, minutes);
        if (clock.isEmpty()) return base;
        return base + " · " + clock + " 도착 예정";
    }

    /** "환승역까지 약 4분 (2정거장) · 19:42 도착 예정" — 기준 시각(anchorMs) 기준의 예상 도착 시각 포함. */
    public static String transferTextAt(Eta e, RouteLeg curLeg, long anchorMs) {
        String base = transferText(e, curLeg);
        if (e == null || !e.valid || base.isEmpty()) return base;
        if (e.transferPassed && !e.hasTransfer) return base; // "환승 완료"
        if (!e.hasTransfer || e.transferStops <= 0) return base;
        return withArrival(base, anchorMs, e.transferMinutes);
    }

    /** "도착역까지 약 18분 (9정거장) · 19:56 도착 예정" — 기준 시각(anchorMs) 기준의 예상 도착 시각 포함. */
    public static String destTextAt(Eta e, RouteLeg curLeg, long anchorMs) {
        String base = destText(e, curLeg);
        if (e == null || !e.valid || base.isEmpty()) return base;
        if (e.destStops <= 0) return base; // "도착역 도착"
        return withArrival(base, anchorMs, e.destMinutes);
    }
}
