package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.List;

public class SubwayDataTest {
    private static SubwayRepository repo;

    @BeforeClass
    public static void load() throws Exception {
        InputStream is = SubwayDataTest.class.getResourceAsStream("/subway_data.json");
        assertNotNull("test resource subway_data.json missing", is);
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        repo = new SubwayRepository(sb.toString());
    }

    @Test
    public void datasetCounts() {
        assertEquals(656, repo.stationCount());
        assertEquals(25, repo.lineCount());
        assertTrue(repo.hasStation("병점"));
        assertTrue(repo.hasStation("서울"));
        assertTrue(repo.hasStation("청량리"));
        assertTrue(repo.hasStation("구로"));
        assertTrue(repo.hasStation("신도림"));
        assertTrue(repo.hasStation("여의도"));
        assertTrue(repo.hasStation("시청"));
        assertTrue(repo.hasStation("강남"));
    }

    @Test
    public void line1_stationCounts() {
        SubwayRepository.LineInfo l1 = repo.getLine("1");
        assertNotNull(l1);
        assertEquals("1호선", l1.name);
        assertEquals(1001, l1.subwayId);
        assertEquals(102, l1.stations.size());
        assertTrue(l1.expressStops.contains("병점"));
        assertTrue(l1.expressStops.contains("수원"));
        assertFalse(l1.expressStops.contains("세류"));
    }

    @Test
    public void line1_byeongjeom_to_seoul_isDirect() {
        List<RouteLeg> legs = repo.findRoute("병점", "서울");
        assertNotNull(legs);
        assertEquals(1, legs.size());
        RouteLeg leg = legs.get(0);
        assertEquals("1", leg.lineId);
        assertEquals(1001, leg.subwayId);
        assertEquals("병점", leg.fromName);
        assertEquals("서울", leg.toName);
        assertEquals(24, leg.stopsBetween());
        assertEquals(25, leg.stops.size());
        String[] mustPass = {"병점", "세류", "수원", "금정", "금천구청", "구로", "신도림", "영등포", "용산", "서울"};
        for (String name : mustPass) {
            assertTrue("missing " + name, leg.stops.stream().anyMatch(s -> s.name.equals(name)));
        }
        // 급행 정차역 표시: 수원 true, 세류 false, 서울 true
        for (StopPoint s : leg.stops) {
            if (s.name.equals("수원")) assertTrue(s.express);
            if (s.name.equals("세류")) assertFalse(s.express);
            if (s.name.equals("서울")) assertTrue(s.express);
        }
    }

    @Test
    public void line1_byeongjeom_to_cheongnyangni_via_seoulCityHall() {
        List<RouteLeg> legs = repo.findRoute("병점", "청량리");
        assertNotNull(legs);
        assertEquals(1, legs.size());
        RouteLeg leg = legs.get(0);
        assertEquals("1", leg.lineId);
        assertEquals("청량리", leg.toName);
        assertEquals(33, leg.stopsBetween());
        String[] mustPass = {"서울", "시청", "종각", "종로3가", "동대문", "동묘앞", "신설동", "제기동", "청량리"};
        for (String name : mustPass) {
            assertTrue("missing " + name, leg.stops.stream().anyMatch(s -> s.name.equals(name)));
        }
        // 역 순서가 병점 → … → 서울 → 시청 → … → 청량리 로 단조롭게 이어지는지
        int prev = -1;
        for (String name : mustPass) {
            int idx = -1;
            for (int i = 0; i < leg.stops.size(); i++) if (leg.stops.get(i).name.equals(name)) idx = i;
            assertTrue(name + " out of order", idx > prev);
            prev = idx;
        }
    }

    @Test
    public void line1_seoul_to_byeongjeom_reverse() {
        List<RouteLeg> legs = repo.findRoute("서울", "병점");
        assertNotNull(legs);
        assertEquals(1, legs.size());
        assertEquals(24, legs.get(0).stopsBetween());
        assertEquals("서울", legs.get(0).stops.get(0).name);
        assertEquals("병점", legs.get(0).stops.get(legs.get(0).stops.size() - 1).name);
    }

    @Test
    public void byeongjeom_to_yeouido_transfers_at_singil() {
        List<RouteLeg> legs = repo.findRoute("병점", "여의도");
        assertNotNull(legs);
        assertEquals(2, legs.size());
        assertEquals("1", legs.get(0).lineId);
        assertEquals("신길", legs.get(0).toName);
        assertEquals("5", legs.get(1).lineId);
        assertEquals("신길", legs.get(1).fromName);
        assertEquals("여의도", legs.get(1).toName);
        assertEquals(1, legs.get(1).stopsBetween());
    }

    @Test
    public void byeongjeom_to_gangnam_shortestRoute() {
        List<RouteLeg> legs = repo.findRoute("병점", "강남");
        assertNotNull(legs);
        // 최단 경로: 1호선 병점→금정 → 4호선 금정→사당 → 2호선 사당→강남
        assertEquals(3, legs.size());
        assertEquals("1", legs.get(0).lineId);
        assertEquals("금정", legs.get(0).toName);
        assertEquals("4", legs.get(1).lineId);
        assertEquals("금정", legs.get(1).fromName);
        assertEquals("사당", legs.get(1).toName);
        assertEquals("2", legs.get(2).lineId);
        assertEquals("사당", legs.get(2).fromName);
        assertEquals("강남", legs.get(2).toName);
        assertTrue(legs.get(2).stopsBetween() > 0);
    }

    @Test
    public void byeongjeom_to_suwon_to_dongtan_multimodal() {
        List<RouteLeg> legs = repo.findRoute("병점", "동탄");
        assertNotNull(legs);
        assertTrue(legs.size() >= 2);
        assertEquals("여의도행이 아닌 동탄 방면", "동탄", legs.get(legs.size() - 1).toName);
    }

    @Test
    public void sameStation_returnsEmpty_andUnknownReturnsNull() {
        assertTrue(repo.findRoute("병점", "병점").isEmpty());
        assertNull(repo.findRoute("병점", "없는역"));
    }

    @Test
    public void search_findsStations() {
        List<SubwayRepository.StationInfo> r = repo.search("병점");
        assertFalse(r.isEmpty());
        assertEquals("병점", r.get(0).name);
        assertTrue(r.get(0).linesDisplay.contains("1호선"));
        List<SubwayRepository.StationInfo> r2 = repo.search("서울역");
        assertTrue(r2.stream().anyMatch(s -> s.name.equals("서울")));
        assertTrue(repo.search("").isEmpty());
    }

    @Test
    public void apiStationName_mapsDisambiguatedNames() {
        assertEquals("신촌(경의중앙선)", repo.apiStationName("신촌(경의)"));
        assertEquals("양평(경의중앙선)", repo.apiStationName("양평(경의)"));
        assertEquals("구리", repo.apiStationName("구리(별내)"));
        assertEquals("병점", repo.apiStationName("병점"));
    }

    @Test
    public void transferStations_haveLineColorsAndExpressInfo() {
        SubwayRepository.LineInfo l9 = repo.getLine("9");
        assertNotNull(l9);
        assertEquals(38, l9.stations.size());
        assertEquals(15, l9.expressStops.size());
        SubwayRepository.LineInfo gtx = repo.getLine("GTX");
        assertNotNull(gtx);
        assertTrue(gtx.stations.contains("수서"));
        assertTrue(gtx.stations.contains("서울"));
        assertTrue(gtx.note.contains("분리"));
        SubwayRepository.LineInfo b = repo.getLine("B");
        assertNotNull(b);
        assertEquals(63, b.stations.size());
        SubwayRepository.LineInfo k = repo.getLine("K");
        assertNotNull(k);
        assertEquals(57, k.stations.size());
    }
}
