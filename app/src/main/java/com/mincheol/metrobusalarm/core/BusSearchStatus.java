package com.mincheol.metrobusalarm.core;

/**
 * v2.5: 정류장 온라인 검색(경기 GBIS · 서울 버스) 진행/결과 상태 문구.
 * 서울 API가 실패·타임아웃이어도 경기 결과는 먼저 보여 주고, 왜 결과가 없는지 원인을 친절히 적는다.
 */
public final class BusSearchStatus {
    private BusSearchStatus() {
    }

    public static String sourcePart(boolean done, int count, String err, String noun) {
        String unit = noun == null ? "건" : noun;
        if (!done) return "검색 중…";
        if (err != null && !err.trim().isEmpty()) return "실패(" + shortErr(err) + ")";
        return count + unit;
    }

    static String shortErr(String err) {
        String e = err == null ? "" : err.trim().replace('\n', ' ');
        if (e.length() > 60) e = e.substring(0, 60) + "…";
        return e;
    }

    /**
     * @param gbisDone 경기 GBIS 응답 완료 여부
     * @param gbisCount 경기 결과 수
     * @param gbisErr 경기 오류 메시지 (없으면 null)
     * @param seoulDone 서울 응답 완료 여부
     * @param seoulCount 서울 결과 수
     * @param seoulErr 서울 오류 메시지 (없으면 null)
     * @param baseCount 내장·직접 등록 기본 목록 수
     */
    public static String build(boolean gbisDone, int gbisCount, String gbisErr,
                               boolean seoulDone, int seoulCount, String seoulErr,
                               int baseCount) {
        StringBuilder sb = new StringBuilder();
        if (!gbisDone && !seoulDone) {
            sb.append("온라인 검색 중… (경기도 · 서울)");
        } else {
            boolean allDone = gbisDone && seoulDone;
            int online = (gbisDone && gbisErr == null ? gbisCount : 0)
                    + (seoulDone && seoulErr == null ? seoulCount : 0);
            if (allDone && online == 0) {
                sb.append("온라인 검색 결과 없음 · ");
            } else if (allDone) {
                sb.append("온라인 ");
            } else {
                sb.append("온라인 검색 중 · ");
            }
            sb.append("경기 ").append(sourcePart(gbisDone, gbisCount, gbisErr, "건"));
            sb.append(" · 서울 ").append(sourcePart(seoulDone, seoulCount, seoulErr, "건"));
            if (allDone && online == 0) {
                sb.append(" · 다른 검색어(예: 병점, 동탄)로 찾아보거나 직접 등록해 보세요");
            }
        }
        if (baseCount > 0) {
            sb.append(" · 기본 목록 ").append(baseCount).append("곳");
        }
        return sb.toString();
    }

    public static String build(boolean gbisDone, int gbisCount, String gbisErr,
                               boolean seoulDone, int seoulCount, String seoulErr) {
        return build(gbisDone, gbisCount, gbisErr, seoulDone, seoulCount, seoulErr, 0);
    }
}
