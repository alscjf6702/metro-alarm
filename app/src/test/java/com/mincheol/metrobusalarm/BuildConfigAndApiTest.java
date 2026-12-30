package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.data.ApiKeyPolicy;
import com.mincheol.metrobusalarm.net.BusApi;
import com.mincheol.metrobusalarm.net.SeoulSubwayApi;

import org.junit.Test;

import java.lang.reflect.Field;

/**
 * v2.2: 빌드 시 주입된 API 키 2종(BuildConfig) 검증 + URL/도착정보 파싱 검증.
 * ⚠ 키 원문은 절대 출력하거나 실패 메시지에 넣지 않는다 — 길이/불리언만 확인한다.
 */
public class BuildConfigAndApiTest {

    @Test
    public void seoulSubwayKey_isInjectedWithoutExposingValue() {
        String k = BuildConfig.DEFAULT_SEOUL_SUBWAY_API_KEY;
        assertNotNull(k);
        assertTrue("SEOUL_SUBWAY_API_KEY가 빌드에 주입되지 않았습니다 (빈 문자열)", k.trim().length() > 0);
        assertTrue("서울 열린데이터광장 키 길이가 비정상적으로 짧습니다: len=" + k.length(), k.length() >= 20);
        assertFalse("키에 공백/줄바꿈이 있으면 안 됩니다", k.contains(" ") || k.contains("\n") || k.contains("\r"));
        assertTrue("HAS_SEOUL_SUBWAY_KEY 불리언", BuildConfig.HAS_SEOUL_SUBWAY_KEY);
        assertTrue("저장 키가 없으면 내장 키를 사용해야 한다", ApiKeyPolicy.usingBuiltIn("", k));
    }

    @Test
    public void publicDataBusKey_isInjectedWithoutExposingValue() {
        String k = BuildConfig.DEFAULT_PUBLIC_DATA_BUS_API_KEY;
        assertNotNull(k);
        assertTrue("PUBLIC_DATA_BUS_API_KEY가 빌드에 주입되지 않았습니다 (빈 문자열)", k.trim().length() > 0);
        assertTrue("공공데이터포털 키 길이가 비정상적으로 짧습니다: len=" + k.length(), k.length() >= 20);
        assertFalse("키에 공백/줄바꿈이 있으면 안 됩니다", k.contains(" ") || k.contains("\n") || k.contains("\r"));
        assertTrue("HAS_PUBLIC_DATA_BUS_KEY 불리언", BuildConfig.HAS_PUBLIC_DATA_BUS_KEY);
        assertTrue("저장 키가 없으면 내장 키를 사용해야 한다", ApiKeyPolicy.usingBuiltIn("", k));
    }

    @Test
    public void seoulBusBaseUrl_usesHttpPort80() throws Exception {
        // v2.2: https(:443) 타임아웃, http(:80) 정상 XML 응답 (실측) → SEOUL 베이스 URL은 http여야 한다
        Field f = BusApi.class.getDeclaredField("SEOUL");
        f.setAccessible(true);
        String base = String.valueOf(f.get(null));
        assertEquals("http://ws.bus.go.kr/api/rest/", base);
        assertFalse("https여서는 안 된다", base.startsWith("https://"));

        Field gbis = BusApi.class.getDeclaredField("GBIS");
        gbis.setAccessible(true);
        assertEquals("https://apis.data.go.kr/6410000/", String.valueOf(gbis.get(null)));
    }

    @Test
    public void seoulSubwayApi_prefersHttp() {
        assertTrue(SeoulSubwayApi.arrivalsUrl("KEY", "병점").startsWith("http://swopenapi.seoul.go.kr/api/subway/"));
        assertTrue(SeoulSubwayApi.positionsUrl("KEY", "1호선").startsWith("http://swopenapi.seoul.go.kr/api/subway/"));
        assertTrue(SeoulSubwayApi.positionsUrl("KEY", "1호선").contains("realtimePosition/0/80/"));
    }

    @Test
    public void arrivalSummary_formatsMinutesAndStations() {
        SeoulSubwayApi.Arrival a = new SeoulSubwayApi.Arrival();
        a.arvlMsg2 = "[2]번째 전역 (구로)";
        a.arvlMsg3 = "구로";
        a.arvlCd = "99";
        a.barvlDt = "0";
        assertEquals(2, a.stationsBefore());
        assertEquals("약 3분 후 (2전역)", a.arrivalSummary());

        // barvlDt(초)가 있으면 그 값으로 분을 계산 (올림)
        a.arvlMsg2 = "[3]번째 전역 (신도림)";
        a.barvlDt = "185";
        assertEquals("약 4분 후 (3전역)", a.arrivalSummary());

        SeoulSubwayApi.Arrival arrive = new SeoulSubwayApi.Arrival();
        arrive.arvlMsg2 = "영등포 도착";
        arrive.arvlCd = "1";
        arrive.barvlDt = "0";
        assertEquals("곧 도착", arrive.arrivalSummary());

        SeoulSubwayApi.Arrival enter = new SeoulSubwayApi.Arrival();
        enter.arvlMsg2 = "영등포 진입";
        enter.arvlCd = "0";
        assertEquals("곧 도착", enter.arrivalSummary());

        SeoulSubwayApi.Arrival prev = new SeoulSubwayApi.Arrival();
        prev.arvlMsg2 = "전역 도착";
        prev.arvlCd = "5";
        assertEquals(0, prev.stationsBefore()); // 명시적 N이 없으므로 0 → 요약에서 1전역으로 보정
        assertEquals("약 2분 후 (1전역)", prev.arrivalSummary());

        SeoulSubwayApi.Arrival express = new SeoulSubwayApi.Arrival();
        express.btrainSttus = "급행";
        assertTrue(express.isExpress());
        assertEquals("급행", express.typeLabel());
    }
}
