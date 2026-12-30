package com.mincheol.metrobusalarm.net;

import com.mincheol.metrobusalarm.core.TimetableParser;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * v2.5: 서울 열린데이터광장 지하철 공식 시간표 API.
 * - 1단계: SearchInfoBySubwayNameService 로 역명 → STATION_CD 조회
 * - 2단계: SearchSTNTimeTableByIDService 로 역별 시간표 조회 (평일1/토2/휴일3, 상행1/하행2)
 * 기본 주소: http://openapi.seoul.go.kr:8088/{key}/json/...
 * (usesCleartextTraffic=true 로 실제 기기에서 호출 가능. 미승인 코드/타임아웃은 예외로 안전 안내)
 */
public class TimetableApi {
    public static final String BASE = "http://openapi.seoul.go.kr:8088/";

    private TimetableApi() {
    }

    /** 역명 검색 URL (STATION_CD 조회). */
    public static String stationInfoUrl(String key, String stationName) {
        return BASE + key.trim() + "/json/SearchInfoBySubwayNameService/1/5/" + SeoulSubwayApi.enc(stationName);
    }

    /** 역별 시간표 URL: weekTag(1 평일, 2 토요일, 3 휴일), inoutTag(1 상행, 2 하행). */
    public static String timetableUrl(String key, String stationCd, int weekTag, int inoutTag) {
        return BASE + key.trim() + "/json/SearchSTNTimeTableByIDService/1/1000/"
                + SeoulSubwayApi.enc(stationCd) + "/" + weekTag + "/" + inoutTag + "/";
    }

    public static List<TimetableParser.StationCode> findStationCodes(String key, String stationName) throws Exception {
        if (key == null || key.trim().isEmpty()) throw new IOException("서울 인증키가 비어 있습니다.");
        return TimetableParser.parseStationCodes(SeoulSubwayApi.httpGet(stationInfoUrl(key, stationName)));
    }

    public static List<TimetableParser.Entry> getTimetable(String key, String stationCd, int weekTag, int inoutTag) throws Exception {
        if (key == null || key.trim().isEmpty()) throw new IOException("서울 인증키가 비어 있습니다.");
        if (stationCd == null || stationCd.trim().isEmpty()) throw new IOException("역 코드가 비어 있습니다.");
        return TimetableParser.parseTimetable(SeoulSubwayApi.httpGet(timetableUrl(key, stationCd, weekTag, inoutTag)));
    }

    /**
     * 같은 역명이 여러 노선에 있을 때(예: 서울역 1·4호선·공항철도·경의선) 현재 노선에 맞는 역 코드를 고른다.
     * preferredLineNames 는 "1호선", "경의중앙선" 같은 표시명. 못 찾으면 첫 번째 코드.
     */
    public static TimetableParser.StationCode pickStationCode(List<TimetableParser.StationCode> codes, List<String> preferredLineNames) {
        if (codes == null || codes.isEmpty()) return null;
        if (preferredLineNames != null && !preferredLineNames.isEmpty()) {
            for (String pref : preferredLineNames) {
                String np = normalizeLine(pref);
                if (np.isEmpty()) continue;
                for (TimetableParser.StationCode sc : codes) {
                    String nc = normalizeLine(sc.lineNum);
                    if (nc.isEmpty()) continue;
                    if (nc.equals(np) || nc.contains(np) || np.contains(nc)) return sc;
                }
            }
        }
        return codes.get(0);
    }

    /** "01호선"→"1호선", "1호선"→"1호선", "경의선"→"경의" 처럼 비교용으로 정규화한다. */
    static String normalizeLine(String s) {
        if (s == null) return "";
        String t = s.trim().replace(" ", "");
        t = t.replace("호선", "");
        t = t.replaceFirst("^0+(\\d)", "$1");
        // 경의중앙선/경의선 → 경의, 수인분당선/분당선 → 수인분당/분당, 인천1호선 → 인천1
        if (t.startsWith("경의")) return "경의";
        if (t.equals("분당") || t.startsWith("수인")) return "분당";
        if (t.startsWith("인천")) return t;
        if (t.startsWith("공항")) return "공항";
        return t;
    }

    public static int defaultWeekTag(Calendar cal) {
        if (cal == null) cal = Calendar.getInstance();
        return TimetableParser.weekTagForDayOfWeek(cal.get(Calendar.DAY_OF_WEEK));
    }

    /** 현재 시각(분) — 00:00 기준. */
    public static int nowMinutes(Calendar cal) {
        if (cal == null) cal = Calendar.getInstance();
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
    }

    public static String weekLabel(int weekTag) {
        if (weekTag == 2) return "토요일";
        if (weekTag == 3) return "휴일";
        return "평일";
    }

    public static String directionLabel(int inoutTag) {
        return inoutTag == 2 ? "하행" : "상행";
    }

    public static List<String> lineNamesFor(com.mincheol.metrobusalarm.data.SubwayRepository repo,
                                            com.mincheol.metrobusalarm.data.SubwayRepository.StationInfo info) {
        List<String> out = new ArrayList<>();
        if (repo == null || info == null || info.lineIds == null) return out;
        for (String id : info.lineIds) {
            com.mincheol.metrobusalarm.data.SubwayRepository.LineInfo li = repo.getLine(id);
            if (li != null && li.name != null && !li.name.isEmpty()) out.add(li.name);
        }
        return out;
    }

    public static String nowTimestamp() {
        return new SimpleDateFormat("HH:mm", Locale.US).format(Calendar.getInstance().getTime());
    }
}
