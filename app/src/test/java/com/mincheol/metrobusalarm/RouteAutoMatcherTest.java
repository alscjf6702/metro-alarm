package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.AlarmGate;
import com.mincheol.metrobusalarm.core.RouteAutoMatcher;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * v2.2: GPS 기반 구간·역 자동 매칭 테스트.
 * 실제 수도권 노선 데이터(subway_data.json)로 여의도 → 신길 → 병점 경로를 만들어
 * 여의도/신길/영등포/안양/병점 위치를 각각 입력했을 때 정확한 구간·역이 선택되는지 검증한다.
 */
public class RouteAutoMatcherTest {
    private static SubwayRepository repo;
    private static List<RouteLeg> route;

    @BeforeClass
    public static void load() throws Exception {
        InputStream is = RouteAutoMatcherTest.class.getResourceAsStream("/subway_data.json");
        assertNotNull("test resource subway_data.json missing", is);
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        repo = new SubwayRepository(sb.toString());
        route = repo.findRoute("여의도", "병점");
        assertNotNull("여의도 → 병점 경로를 찾지 못했습니다", route);
    }

    private static double[] at(String station) {
        SubwayRepository.StationInfo s = repo.getStation(station);
        assertNotNull(station + " 역이 데이터에 없습니다", s);
        return new double[]{s.lat, s.lng};
    }

    private static int indexOf(RouteLeg leg, String name) {
        for (int i = 0; i < leg.stops.size(); i++) {
            if (leg.stops.get(i).name.equals(name)) return i;
        }
        return -1;
    }

    @Test
    public void routeStructure_is5Then1() {
        assertEquals(2, route.size());
        assertEquals("5호선", route.get(0).lineName);
        assertEquals("여의도", route.get(0).fromName);
        assertEquals("신길", route.get(0).toName);
        assertEquals("1호선", route.get(1).lineName);
        assertEquals("신길", route.get(1).fromName);
        assertEquals("병점", route.get(1).toName);
    }

    @Test
    public void nearest_atYeoouido_picksLeg0Origin() {
        double[] p = at("여의도");
        RouteAutoMatcher.Match m = RouteAutoMatcher.nearest(route, p[0], p[1]);
        assertTrue(m.valid());
        assertEquals(0, m.legIndex);
        assertEquals(0, m.stopIndex);
        assertEquals("여의도", m.stationName);
        assertTrue(m.distanceMeters < 1.0);
    }

    @Test
    public void nearest_atSingil_transferStationPicksLaterLeg1Start() {
        double[] p = at("신길");
        RouteAutoMatcher.Match m = RouteAutoMatcher.nearest(route, p[0], p[1]);
        assertTrue(m.valid());
        assertEquals("환승역 동률은 진행 방향(뒤쪽) 구간을 선택", 1, m.legIndex);
        assertEquals(0, m.stopIndex);
        assertEquals("신길", m.stationName);
    }

    @Test
    public void nearest_atYeongdeungpo_skipsLeg0AndPicksLeg1() {
        double[] p = at("영등포");
        RouteAutoMatcher.Match m = RouteAutoMatcher.nearest(route, p[0], p[1]);
        assertTrue(m.valid());
        assertEquals(1, m.legIndex);
        int idx = indexOf(route.get(1), "영등포");
        assertTrue("1호선 구간에 영등포역이 있어야 한다", idx > 0);
        assertEquals(idx, m.stopIndex);
        assertEquals("영등포", m.stationName);
        assertEquals("1호선", m.lineLabel);
    }

    @Test
    public void nearest_atAnyang_picksLeg1() {
        double[] p = at("안양");
        RouteAutoMatcher.Match m = RouteAutoMatcher.nearest(route, p[0], p[1]);
        assertTrue(m.valid());
        assertEquals(1, m.legIndex);
        assertEquals(indexOf(route.get(1), "안양"), m.stopIndex);
        assertEquals("안양", m.stationName);
    }

    @Test
    public void nearest_atByeongjeom_picksLastStop() {
        double[] p = at("병점");
        RouteAutoMatcher.Match m = RouteAutoMatcher.nearest(route, p[0], p[1]);
        assertTrue(m.valid());
        assertEquals(1, m.legIndex);
        assertEquals(route.get(1).stops.size() - 1, m.stopIndex);
        assertEquals("병점", m.stationName);
    }

    @Test
    public void nearest_farAway_isInvalid() {
        RouteAutoMatcher.Match m = RouteAutoMatcher.nearest(route, 35.0, 129.0);
        assertFalse(m.valid());
    }

    @Test
    public void nearest_thresholdIs1500m() {
        List<RouteLeg> legs = new ArrayList<>();
        RouteLeg leg = new RouteLeg();
        leg.type = RouteLeg.TYPE_SUBWAY;
        leg.lineName = "테스트선";
        leg.fromName = "A";
        leg.toName = "B";
        leg.stops.add(new StopPoint("A", 37.5000, 127.0000, ""));
        leg.stops.add(new StopPoint("B", 37.5100, 127.0000, ""));
        legs.add(leg);

        // A에서 남쪽으로 약 1.0km → 반경 안
        double lat1km = 37.5000 - 1000.0 / 110540.0;
        RouteAutoMatcher.Match in = RouteAutoMatcher.nearest(legs, lat1km, 127.0000);
        assertTrue(in.valid());
        assertEquals(0, in.legIndex);
        assertEquals(0, in.stopIndex);
        // A에서 남쪽으로 약 2.0km → 반경 밖
        double lat2km = 37.5000 - 2000.0 / 110540.0;
        assertFalse(RouteAutoMatcher.nearest(legs, lat2km, 127.0000).valid());
    }

    @Test
    public void tracker_initialMatchAtYeongdeungpoStartsFromLeg1() {
        RouteAutoMatcher.Tracker t = new RouteAutoMatcher.Tracker();
        double[] p = at("영등포");
        RouteAutoMatcher.Match m = t.update(route, p[0], p[1]);
        assertTrue(m.valid());
        assertEquals("최초 매칭은 1회 관측으로 즉시 반영", 1, m.legIndex);
        assertEquals(indexOf(route.get(1), "영등포"), m.stopIndex);
        assertEquals(1, t.legIndex());
    }

    @Test
    public void tracker_glitchDoesNotSwitchLeg_secondConfirmSwitches() {
        RouteAutoMatcher.Tracker t = new RouteAutoMatcher.Tracker();
        double[] yeouido = at("여의도");
        RouteAutoMatcher.Match m0 = t.update(route, yeouido[0], yeouido[1]);
        assertEquals(0, m0.legIndex);
        assertEquals(0, m0.stopIndex);

        // GPS가 갑자기 안양으로 튐: 1회 관측으로는 전환하지 않는다
        double[] anyang = at("안양");
        RouteAutoMatcher.Match m1 = t.update(route, anyang[0], anyang[1]);
        assertEquals("1회 튐은 무시", 0, m1.legIndex);
        assertEquals(0, m1.stopIndex);

        // 연속 두 번째 관측 → 1구간을 건너뛰고 1호선 안양역부터 추적
        RouteAutoMatcher.Match m2 = t.update(route, anyang[0], anyang[1]);
        assertEquals(1, m2.legIndex);
        assertEquals(indexOf(route.get(1), "안양"), m2.stopIndex);
        assertEquals("안양", m2.stationName);
    }

    @Test
    public void tracker_neverGoesBackToEarlierLegOrEarlierStop() {
        RouteAutoMatcher.Tracker t = new RouteAutoMatcher.Tracker();
        double[] anyang = at("안양");
        RouteAutoMatcher.Match m = t.update(route, anyang[0], anyang[1]);
        assertEquals(1, m.legIndex);
        int anyangIdx = m.stopIndex;

        // 다시 여의도로 GPS가 튀어도 지나온 0구간으로 돌아가지 않는다
        double[] yeouido = at("여의도");
        for (int i = 0; i < 4; i++) {
            RouteAutoMatcher.Match back = t.update(route, yeouido[0], yeouido[1]);
            assertEquals(1, back.legIndex);
            assertEquals(anyangIdx, back.stopIndex);
        }

        // 같은 구간에서 뒤쪽 역(영등포)으로 튀어도 인덱스는 단조 증가(뒤로 가지 않음)
        double[] yeongdeungpo = at("영등포");
        RouteAutoMatcher.Match jitter = t.update(route, yeongdeungpo[0], yeongdeungpo[1]);
        assertEquals(1, jitter.legIndex);
        assertEquals(anyangIdx, jitter.stopIndex);
    }

    @Test
    public void tracker_sameLegAdvancesMonotonically() {
        RouteAutoMatcher.Tracker t = new RouteAutoMatcher.Tracker();
        double[] singil = at("신길");
        RouteAutoMatcher.Match m0 = t.update(route, singil[0], singil[1]);
        assertEquals(1, m0.legIndex);
        assertEquals(0, m0.stopIndex);

        double[] yeongdeungpo = at("영등포");
        RouteAutoMatcher.Match m1 = t.update(route, yeongdeungpo[0], yeongdeungpo[1]);
        assertEquals(1, m1.legIndex);
        assertEquals(indexOf(route.get(1), "영등포"), m1.stopIndex);

        RouteAutoMatcher.Match m2 = t.update(route, singil[0], singil[1]);
        assertEquals("같은 구간에서 뒤 역으로 되돌아가지 않는다", indexOf(route.get(1), "영등포"), m2.stopIndex);
    }

    @Test
    public void tracker_observationFailureKeepsState() {
        RouteAutoMatcher.Tracker t = new RouteAutoMatcher.Tracker();
        double[] yeouido = at("여의도");
        t.update(route, yeouido[0], yeouido[1]);
        RouteAutoMatcher.Match lost = t.update(route, 0.0, 0.0);
        assertEquals(0, lost.legIndex);
        assertEquals("여의도", lost.stationName);
    }

    @Test
    public void label_matchesBriefExample() {
        RouteLeg leg = route.get(1);
        int idx = indexOf(leg, "영등포");
        assertEquals("현재 위치 반영: 1호선 영등포역 → 병점역 (남은 " + (leg.stops.size() - 1 - idx) + "역)",
                RouteAutoMatcher.reflectBanner(leg, idx));
        assertEquals("1호선 영등포역 → 병점역 (남은 " + (leg.stops.size() - 1 - idx) + "역)",
                RouteAutoMatcher.currentLocationLabel(leg, idx));
    }

    @Test
    public void label_busUsesStopUnit() {
        RouteLeg bus = new RouteLeg();
        bus.type = RouteLeg.TYPE_BUS;
        bus.routeName = "1000";
        bus.fromName = "병점역후문";
        bus.toName = "병점역";
        bus.stops.add(new StopPoint("병점역후문", 37.2, 127.0, ""));
        bus.stops.add(new StopPoint("병점역", 37.21, 127.01, ""));
        assertEquals("1000번 버스 병점역후문 → 병점역 (남은 1정류장)",
                RouteAutoMatcher.currentLocationLabel(bus, 0));
    }

    @Test
    public void gate_jumpToSkipsLegsAndResetsFireLock() {
        AlarmGate g = new AlarmGate();
        assertTrue(g.markFired());
        assertTrue(g.isFired());
        g.jumpTo(0); // 같은 구간으로는 변경 없음
        assertTrue(g.isFired());
        g.jumpTo(1); // 앞 구간으로 건너뛰기 → 새 구간은 다시 1회 발화 가능
        assertEquals(1, g.legIndex());
        assertFalse(g.isFired());
        assertFalse(g.isAlarming());
        assertTrue(g.canFire());
        assertTrue(g.markFired());
        assertFalse("건너뛴 구간에서도 1회만 발화", g.markFired());
    }
}
