package com.mincheol.metrobusalarm.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * v2.3: 상단 배너 · 모니터 알림 · 내 열차 요약 카드 · 전체화면 바 문구를 만든다.
 *
 * v2.2 버그: 서비스가 AlarmState.status 안에 '현재 위치 반영' 과 '⏱ 환승 완료 · 도착역까지 …' 줄을
 * 넣은 상태에서 화면이 이를 전용 줄(bannerEta/bannerMatch)로 한 번 더 그려 같은 문구가 2번씩 보였다.
 * 이제 상태(status)에는 기본 상태 줄만 담고, ETA/위치 반영 줄은 여기서 각각 정확히 1번만 조합한다.
 * (방어적으로 상태에 같은 줄이 들어와도 중복 줄을 제거한다.)
 */
public final class StatusFormatter {

    private StatusFormatter() {
    }

    /** "환승 완료 · 도착역까지 약 12분 (6정거장)" 처럼 환승/도착 ETA 두 문구를 합친다. 중복은 제거. */
    public static String joinEta(String transfer, String dest) {
        String a = transfer == null ? "" : transfer.trim();
        String b = dest == null ? "" : dest.trim();
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        if (a.equals(b)) return a;
        return a + " · " + b;
    }

    /** 배너 ETA 전용 줄: "⏱ 환승 완료 · 도착역까지 약 12분 (6정거장)" */
    public static String etaLine(String transfer, String dest) {
        String eta = joinEta(transfer, dest);
        return eta.isEmpty() ? "" : "⏱ " + eta;
    }

    /** 배너 위치 반영 전용 줄: "📍 현재 위치 반영: 1호선 군포역 → 병점역 (남은 6역)" */
    public static String matchLine(String matchText) {
        String mt = matchText == null ? "" : matchText.trim();
        return mt.isEmpty() ? "" : "📍 " + mt;
    }

    /** 줄 앞머리의 이모지/기호(⏱ 📍 ↪ 🏁 ● 🔔 📡 등)를 떼고 비교용 키를 만든다. */
    static String lineKey(String line) {
        if (line == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (Character.isLetterOrDigit(c)) sb.append(c);
            else if (c == '·' || c == '(' || c == ')' || c == '→' || c == '~' || c == '%') sb.append(c);
        }
        return sb.toString();
    }

    /** 빈 줄을 버리고, 같은 내용(이모지만 다른 경우 포함)의 줄이 두 번 나오면 뒤의 줄을 제거한다. */
    public static String dedupeLines(String text) {
        if (text == null) return "";
        String[] lines = text.split("\n");
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty()) continue;
            String key = lineKey(line);
            if (key.isEmpty()) {
                if (seen.add(line)) out.add(line);
            } else if (seen.add(key)) {
                out.add(line);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String l : out) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(l);
        }
        return sb.toString();
    }

    /**
     * 상단 배너의 상태 본문: ⏱(ETA) · 📍(위치 반영) 전용 줄은 배너가 별도 뷰로 그리므로 본문에서는 뺀다.
     * 나머지 줄도 중복이 있으면 1번만 남긴다.
     */
    public static String bannerStatus(String status) {
        if (status == null) return "";
        String[] lines = status.split("\n");
        List<String> kept = new ArrayList<>();
        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("⏱") || line.startsWith("📍")) continue;
            kept.add(line);
        }
        StringBuilder sb = new StringBuilder();
        for (String l : kept) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(l);
        }
        return dedupeLines(sb.toString());
    }

    /**
     * 모니터 알림 본문: 상태 + ETA + 위치 반영을 각각 정확히 1번씩만 포함한다.
     */
    public static String notificationText(String status, String matchText, String transfer, String dest) {
        String base = bannerStatus(dedupeLines(status));
        String eta = etaLine(transfer, dest);
        String mt = matchLine(matchText);
        List<String> parts = new ArrayList<>();
        if (!base.isEmpty()) parts.add(base);
        if (!eta.isEmpty()) parts.add(eta);
        if (!mt.isEmpty()) parts.add(mt);
        String joined = joinLines(parts);
        return dedupeLines(joined);
    }

    private static String joinLines(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(p);
        }
        return sb.toString();
    }

    /**
     * "현재 위치: 1호선 군포역 도착 중" → "군포역 도착 중".
     * "현재 위치: 1000번 버스 병점역후문 → 병점역 방향 이동 중 (GPS)" → "병점역후문 → 병점역 방향 이동 중 (GPS)"
     */
    public static String shortPosition(String trainPosText) {
        if (trainPosText == null) return "";
        String s = trainPosText.trim();
        if (s.startsWith("📡")) s = s.substring(1).trim();
        if (s.startsWith("현재 위치:")) s = s.substring("현재 위치:".length()).trim();
        if (s.isEmpty()) return "";
        // 노선 라벨(1호선 / 1000번 버스) 제거
        int sp = s.indexOf(' ');
        if (sp > 0) {
            String first = s.substring(0, sp);
            String rest = s.substring(sp + 1).trim();
            if (first.endsWith("호선")) {
                s = rest;
            } else if (first.endsWith("번")) {
                s = rest.startsWith("버스 ") ? rest.substring("버스 ".length()).trim() : rest;
            } else if (first.endsWith("버스")) {
                s = rest;
            }
        }
        return s;
    }

    /**
     * 컴팩트 배너 · 전체화면 상단 바용 한 줄 요약: "군포역 도착 중 · 도착역까지 약 12분 (6정거장)"
     * 한 줄에 들어가야 하므로 환승/도착 ETA 중 도착역까지 남은 시간을 우선한다(없으면 환승역까지).
     */
    public static String compactSummary(String trainPosText, String transfer, String dest) {
        String pos = shortPosition(trainPosText);
        String d = dest == null ? "" : dest.trim();
        String tr = transfer == null ? "" : transfer.trim();
        String eta = !d.isEmpty() ? d : tr;
        if (pos.isEmpty()) return eta;
        if (eta.isEmpty()) return pos;
        return pos + " · " + eta;
    }

    /**
     * 내 열차 탭 2줄 요약 카드의 둘째 줄: "⏱ 환승 완료 · 도착역까지 약 12분 (6정거장) · 19:56 도착 예정"
     * ETA가 없으면 위치 반영 문구로 대체한다.
     */
    public static String trainDetail(String transfer, String dest, String matchText) {
        String eta = joinEta(transfer, dest);
        if (!eta.isEmpty()) return "⏱ " + eta;
        String mt = matchText == null ? "" : matchText.trim();
        return mt.isEmpty() ? "" : "📍 " + mt;
    }

    /**
     * v2.4: ETA 문구에 실시간 기준 도착 예정 시각(예: "19:56 도착 예정")을 안전하게 붙인다.
     * 이미 들어 있으면 중복으로 붙이지 않고(방어), 분이 0 이하이거나 시각이 이상하면 원문 그대로 돌려준다.
     * 예: "도착역까지 약 18분 (9정거장)" → "도착역까지 약 18분 (9정거장) · 19:56 도착 예정"
     */
    public static String withArrival(String etaText, long anchorMs, int minutes) {
        return EtaCalculator.withArrival(etaText, anchorMs, minutes);
    }

    // ================= v2.7: 도착역 도착 알림 · 자동 종료 문구 =================

    /**
     * 도착 알림 제목. 예)
     *  - 최종 지하철: "병점역 도착 · 내리세요"
     *  - 최종 버스:   "병점역후문 정류장 도착 · 내리세요"
     *  - 환승역:      "신길역 도착 · 1호선으로 갈아타세요."
     */
    public static String arrivalTitle(String targetName, boolean bus, boolean transfer, String transferInstruction) {
        String n = targetName == null ? "" : targetName.trim();
        String label = bus ? (n.endsWith("정류장") ? n : n + " 정류장") : AlarmLogic.stationWithSuffix(n, false);
        if (transfer) {
            String ins = transferInstruction == null ? "" : transferInstruction.trim();
            return ins.isEmpty() ? label + " 도착" : label + " 도착 · " + ins;
        }
        return label + " 도착 · 내리세요";
    }

    /** 자동 종료 카운트다운 줄. 예: "⏳ 8초 후 자동 종료 · 움직이면 다시 10초" */
    public static String arrivalCountdownLine(int remainingSeconds) {
        int s = Math.max(0, remainingSeconds);
        return "⏳ " + s + "초 후 자동 종료 · 움직이면 다시 10초";
    }

    /** 컴팩트 배너용 짧은 카운트다운. 예: "⏳ 8초 후 자동 종료" */
    public static String arrivalCountdownShort(int remainingSeconds) {
        int s = Math.max(0, remainingSeconds);
        return "⏳ " + s + "초 후 자동 종료";
    }

    /**
     * 자동 종료 완료 알림 문구.
     *  - QUIET_TIMEOUT: "병점역 도착 후 10초간 움직임이 없어 알림을 자동 종료했어요."
     *  - MAX_WAIT:      "병점역 도착 후 최대 대기 시간(3분)이 지나 알림을 자동 종료했어요."
     *  - MOVED_AWAY:    "병점역에서 400m 이상 멀어져 알림을 자동 종료했어요."
     */
    public static String autoStopMessage(String stopLabel, String reason) {
        String n = stopLabel == null ? "" : stopLabel.trim();
        if ("MAX_WAIT".equals(reason)) return n + " 도착 후 최대 대기 시간(3분)이 지나 알림을 자동 종료했어요.";
        if ("MOVED_AWAY".equals(reason)) return n + "에서 400m 이상 멀어져 알림을 자동 종료했어요.";
        return n + " 도착 후 10초간 움직임이 없어 알림을 자동 종료했어요.";
    }
}
