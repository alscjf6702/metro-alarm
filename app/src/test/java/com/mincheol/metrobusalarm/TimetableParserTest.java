package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.mincheol.metrobusalarm.core.TimetableParser;
import com.mincheol.metrobusalarm.net.TimetableApi;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

/**
 * v2.5: 서울 열린데이터광장 지하철 공식 시간표 파서 테스트.
 *  - 정상 JSON (SearchSTNTimeTableByIDService 샘플 응답 형태) 파싱
 *  - 에러 코드(INFO-200, ERROR-332 등) · 깨진 JSON · 빈 결과 안전 처리
 *  - 현재 시각 이후 다가오는 열차 필터링/정렬/제한, 첫차~막차 요약
 *  - 역명 → STATION_CD 매핑(같은 역명 여러 노선 중 노선 선택)
 */
public class TimetableParserTest {

    private static final String SAMPLE_TIMETABLE = "{"
            + "\"SearchSTNTimeTableByIDService\":{"
            + "\"list_total_count\":239,"
            + "\"RESULT\":{\"CODE\":\"INFO-000\",\"MESSAGE\":\"정상 처리되었습니다\"},"
            + "\"row\":["
            + "{\"LINE_NUM\":\"02호선\",\"FR_CODE\":\"222\",\"STATION_CD\":\"0222\",\"STATION_NM\":\"강남\",\"TRAIN_NO\":\"2016\","
            + "\"ARRIVETIME\":\"05:35:30\",\"LEFTTIME\":\"05:36:00\",\"ORIGINSTATION\":\"0219\",\"DESTSTATION\":\"0211\","
            + "\"SUBWAYSNAME\":\"삼성\",\"SUBWAYENAME\":\"성수\",\"WEEK_TAG\":\"1\",\"INOUT_TAG\":\"1\",\"EXPRESS_YN\":\"G\"},"
            + "{\"LINE_NUM\":\"02호선\",\"FR_CODE\":\"222\",\"STATION_CD\":\"0222\",\"STATION_NM\":\"강남\",\"TRAIN_NO\":\"2028\","
            + "\"ARRIVETIME\":\"06:09:00\",\"LEFTTIME\":\"06:09:30\",\"SUBWAYSNAME\":\"삼성\",\"SUBWAYENAME\":\"성수\","
            + "\"WEEK_TAG\":\"1\",\"INOUT_TAG\":\"1\",\"EXPRESS_YN\":\"G\"},"
            + "{\"LINE_NUM\":\"02호선\",\"FR_CODE\":\"222\",\"STATION_CD\":\"0222\",\"STATION_NM\":\"강남\",\"TRAIN_NO\":\"2026\","
            + "\"ARRIVETIME\":\"06:02:00\",\"LEFTTIME\":\"06:02:30\",\"SUBWAYSNAME\":\"삼성\",\"SUBWAYENAME\":\"성수\","
            + "\"WEEK_TAG\":\"1\",\"INOUT_TAG\":\"1\",\"EXPRESS_YN\":\"G\"},"
            + "{\"LINE_NUM\":\"02호선\",\"FR_CODE\":\"222\",\"STATION_CD\":\"0222\",\"STATION_NM\":\"강남\",\"TRAIN_NO\":\"2999\","
            + "\"ARRIVETIME\":\"24:47:00\",\"LEFTTIME\":\"24:48:40\",\"SUBWAYSNAME\":\"삼성\",\"SUBWAYENAME\":\"성수\","
            + "\"WEEK_TAG\":\"1\",\"INOUT_TAG\":\"1\",\"EXPRESS_YN\":\"G\"}"
            + "]}}";

    private static final String SAMPLE_STATION_NAMES = "{"
            + "\"SearchInfoBySubwayNameService\":{"
            + "\"list_total_count\":4,"
            + "\"RESULT\":{\"CODE\":\"INFO-000\",\"MESSAGE\":\"정상 처리되었습니다\"},"
            + "\"row\":["
            + "{\"STATION_CD\":\"1251\",\"STATION_NM\":\"서울역\",\"LINE_NUM\":\"경의선\",\"FR_CODE\":\"P313\"},"
            + "{\"STATION_CD\":\"0426\",\"STATION_NM\":\"서울역\",\"LINE_NUM\":\"04호선\",\"FR_CODE\":\"426\"},"
            + "{\"STATION_CD\":\"4201\",\"STATION_NM\":\"서울역\",\"LINE_NUM\":\"공항철도\",\"FR_CODE\":\"A01\"},"
            + "{\"STATION_CD\":\"0150\",\"STATION_NM\":\"서울역\",\"LINE_NUM\":\"01호선\",\"FR_CODE\":\"133\"}"
            + "]}}";

    @Test
    public void parseTimetable_sampleJson_readsAllFieldsAndTime() throws Exception {
        List<TimetableParser.Entry> list = TimetableParser.parseTimetable(SAMPLE_TIMETABLE);
        assertEquals(4, list.size());
        TimetableParser.Entry e = list.get(0);
        assertEquals("02호선", e.lineNum);
        assertEquals("0222", e.stationCd);
        assertEquals("강남", e.stationName);
        assertEquals("2016", e.trainNo);
        assertEquals("05:35:30", e.arrivalTime);
        assertEquals("05:36:00", e.leftTime);
        assertEquals("삼성", e.via);
        assertEquals("성수", e.dest);
        assertEquals("1", e.weekTag);
        assertEquals("1", e.inoutTag);
        assertEquals("G", e.expressYn);
        assertEquals("LEFTTIME 우선 → 05:36", 5 * 60 + 36, e.minutes);
        assertEquals("05:36", e.hhmm());
        assertEquals("삼성 방면 · 성수행", e.directionLabel());
        assertEquals("24:48", list.get(3).hhmm());
        assertEquals(24 * 60 + 48, list.get(3).minutes);
    }

    @Test
    public void parseTimetable_errorCodes_throwFriendlyAndNeverCrash() {
        String info200 = "{\"SearchSTNTimeTableByIDService\":{\"RESULT\":{\"CODE\":\"INFO-200\",\"MESSAGE\":\"해당하는 데이터가 없습니다.\"},\"row\":[]}}";
        try {
            TimetableParser.parseTimetable(info200);
            fail("INFO-200 은 TimetableException 이어야 한다");
        } catch (TimetableParser.TimetableException e) {
            assertEquals("INFO-200", e.code);
            String friendly = TimetableParser.friendlyError(e.code, e.getMessage());
            assertTrue(friendly, friendly.contains("시간표를 불러오지 못했습니다"));
            assertTrue(friendly, friendly.contains("INFO-200"));
            assertTrue(friendly, friendly.contains("활용신청"));
        }

        String err332 = "{\"RESULT\":{\"CODE\":\"ERROR-332\",\"MESSAGE\":\"활용신청이 되지 않은 서비스입니다.\"}}";
        try {
            TimetableParser.parseStationCodes(err332);
            fail("ERROR-332 는 TimetableException 이어야 한다");
        } catch (TimetableParser.TimetableException e) {
            assertEquals("ERROR-332", e.code);
            String friendly = TimetableParser.friendlyError(e.code, e.getMessage());
            assertTrue(friendly, friendly.contains("ERROR-332"));
            assertTrue(friendly, friendly.contains("활용신청"));
        }

        // 서울 실시간 API 형식의 errorMessage
        String em = "{\"errorMessage\":{\"status\":500,\"code\":\"ERROR-500\",\"message\":\"서버 오류\"}}";
        try {
            TimetableParser.parseTimetable(em);
            fail("errorMessage 코드도 예외");
        } catch (TimetableParser.TimetableException e) {
            assertEquals("ERROR-500", e.code);
            assertTrue(TimetableParser.friendlyError(e.code, e.getMessage()).contains("ERROR-500"));
        }

        // 깨진 JSON / 빈 문자열도 크래시하지 않고 TimetableException
        for (String bad : new String[]{"", "not json", "<xml>error</xml>", null}) {
            try {
                TimetableParser.parseTimetable(bad);
                fail("깨진 응답은 예외: " + bad);
            } catch (TimetableParser.TimetableException e) {
                assertNotNull(e.getMessage());
                assertTrue(TimetableParser.friendlyError(e.code, e.getMessage()).contains("시간표를 불러오지 못했습니다"));
            }
        }
    }

    @Test
    public void parseTimetable_emptyResult_isEmptyList() throws Exception {
        String empty = "{\"SearchSTNTimeTableByIDService\":{\"list_total_count\":0,\"RESULT\":{\"CODE\":\"INFO-000\",\"MESSAGE\":\"정상 처리되었습니다\"},\"row\":[]}}";
        List<TimetableParser.Entry> list = TimetableParser.parseTimetable(empty);
        assertNotNull(list);
        assertEquals(0, list.size());
        assertEquals("", TimetableParser.summary(list));
        assertEquals(0, TimetableParser.upcoming(list, 600, 5).size());

        // row 가 단일 객체로 오는 변형도 처리
        String single = "{\"SearchSTNTimeTableByIDService\":{\"RESULT\":{\"CODE\":\"INFO-000\"},\"row\":{\"STATION_CD\":\"0150\",\"LEFTTIME\":\"05:00:00\",\"DEPARTTIME\":\"\"}}}";
        List<TimetableParser.Entry> one = TimetableParser.parseTimetable(single);
        assertEquals(1, one.size());
        assertEquals(300, one.get(0).minutes);
    }

    @Test
    public void upcoming_filtersAfterNow_sortsAndLimits() throws Exception {
        List<TimetableParser.Entry> all = TimetableParser.parseTimetable(SAMPLE_TIMETABLE);
        // 06:00 현재 → 05:36 제외, 06:02 / 06:09 / 24:48 이 시간순으로
        List<TimetableParser.Entry> up = TimetableParser.upcoming(all, 6 * 60, 10);
        assertEquals(3, up.size());
        assertEquals("06:02", up.get(0).hhmm());
        assertEquals("06:09", up.get(1).hhmm());
        assertEquals("24:48", up.get(2).hhmm());

        // limit 적용
        List<TimetableParser.Entry> limited = TimetableParser.upcoming(all, 6 * 60, 2);
        assertEquals(2, limited.size());
        assertEquals("06:02", limited.get(0).hhmm());

        // 딱 같은 시각은 포함 (이후 = now 이상)
        List<TimetableParser.Entry> eq = TimetableParser.upcoming(all, 6 * 60 + 2, 10);
        assertEquals("06:02", eq.get(0).hhmm());

        // 막차 이후 시각이면 남은 열차 없음
        assertEquals(0, TimetableParser.upcoming(all, 25 * 60, 10).size());

        // 0시 기준이면 전체
        assertEquals(4, TimetableParser.upcoming(all, 0, 10).size());
    }

    @Test
    public void summary_firstLastAndTotal() throws Exception {
        List<TimetableParser.Entry> all = TimetableParser.parseTimetable(SAMPLE_TIMETABLE);
        assertEquals("첫차 05:36 · 막차 24:48 · 총 4편", TimetableParser.summary(all));
    }

    @Test
    public void toMinutes_handlesFormatsAndInvalidValues() {
        assertEquals(5 * 60 + 36, TimetableParser.toMinutes("05:36:00"));
        assertEquals(5 * 60 + 36, TimetableParser.toMinutes("053600"));
        assertEquals(24 * 60 + 48, TimetableParser.toMinutes("24:48:40"));
        assertEquals(5 * 60 + 36, TimetableParser.toMinutes("5:36"));
        assertEquals(5 * 60 + 36, TimetableParser.toMinutes("53600"));
        assertEquals(-1, TimetableParser.toMinutes(""));
        assertEquals(-1, TimetableParser.toMinutes(null));
        assertEquals(-1, TimetableParser.toMinutes("abc"));
        assertEquals(-1, TimetableParser.toMinutes("25:99"));
        assertEquals("06:02", TimetableParser.hhmm(TimetableParser.nowMinutes(6, 2)));
        assertEquals("", TimetableParser.hhmm(-1));
    }

    @Test
    public void parseStationCodes_andPickMatchingLine() throws Exception {
        List<TimetableParser.StationCode> codes = TimetableParser.parseStationCodes(SAMPLE_STATION_NAMES);
        assertEquals(4, codes.size());
        assertEquals("1251", codes.get(0).stationCd);
        assertEquals("경의선", codes.get(0).lineNum);
        assertEquals("P313", codes.get(0).frCode);

        // 같은 '서울역' 이라도 노선에 맞는 코드를 고른다
        assertEquals("0150", TimetableApi.pickStationCode(codes, Arrays.asList("1호선")).stationCd);
        assertEquals("0426", TimetableApi.pickStationCode(codes, Arrays.asList("4호선")).stationCd);
        assertEquals("4201", TimetableApi.pickStationCode(codes, Arrays.asList("공항철도")).stationCd);
        assertEquals("1251", TimetableApi.pickStationCode(codes, Arrays.asList("경의중앙선")).stationCd);
        assertEquals("첫 후보 폴백", "1251", TimetableApi.pickStationCode(codes, new ArrayList<String>()).stationCd);
        assertEquals(null, TimetableApi.pickStationCode(new ArrayList<TimetableParser.StationCode>(), Arrays.asList("1호선")));

        // 02호선 ↔ 2호선 정규화
        TimetableParser.StationCode sc = new TimetableParser.StationCode();
        sc.stationCd = "0222";
        sc.lineNum = "02호선";
        assertEquals("0222", TimetableApi.pickStationCode(Arrays.asList(sc), Arrays.asList("2호선")).stationCd);
    }

    @Test
    public void urlBuilders_andLabels() {
        String info = TimetableApi.stationInfoUrl("KEY", "서울역");
        assertTrue(info, info.startsWith("http://openapi.seoul.go.kr:8088/KEY/json/SearchInfoBySubwayNameService/1/5/"));
        String tt = TimetableApi.timetableUrl("KEY", "0150", 1, 2);
        assertEquals("http://openapi.seoul.go.kr:8088/KEY/json/SearchSTNTimeTableByIDService/1/1000/0150/1/2/", tt);
        assertTrue(TimetableApi.BASE.startsWith("http://openapi.seoul.go.kr:8088/"));

        assertEquals("평일", TimetableApi.weekLabel(1));
        assertEquals("토요일", TimetableApi.weekLabel(2));
        assertEquals("휴일", TimetableApi.weekLabel(3));
        assertEquals("상행", TimetableApi.directionLabel(1));
        assertEquals("하행", TimetableApi.directionLabel(2));

        assertEquals(2, TimetableParser.weekTagForDayOfWeek(Calendar.SATURDAY));
        assertEquals(3, TimetableParser.weekTagForDayOfWeek(Calendar.SUNDAY));
        assertEquals(1, TimetableParser.weekTagForDayOfWeek(Calendar.MONDAY));
        assertEquals(1, TimetableParser.weekTagForDayOfWeek(Calendar.WEDNESDAY));
    }
}
