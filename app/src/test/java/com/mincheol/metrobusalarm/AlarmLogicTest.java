package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.AlarmLogic;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class AlarmLogicTest {

    /** 위도 37.5에서 남쪽으로 1km 간격의 정류장 4개 (A-B-C-D). */
    private List<StopPoint> lineStops(boolean expressEveryTwo) {
        List<StopPoint> stops = new ArrayList<>();
        double lat = 37.5;
        double step = 1000.0 / 110540.0; // 1km in latitude degrees
        String[] names = {"A", "B", "C", "D"};
        for (int i = 0; i < 4; i++) {
            StopPoint s = new StopPoint(names[i], lat - i * step, 127.0, "id" + i);
            s.express = expressEveryTwo && (i % 2 == 0);
            stops.add(s);
        }
        return stops;
    }

    private double latAtKm(double km) {
        return 37.5 - (km / 110.54);
    }

    @Test
    public void routeProgress_projectsOntoLine() {
        List<StopPoint> stops = lineStops(false);
        AlarmLogic.Progress p = AlarmLogic.routeProgress(stops, latAtKm(1.5), 127.0);
        assertTrue(p.valid);
        assertEquals(1.5, p.index, 0.05);
        assertEquals(1, p.nearestIndex);
        assertTrue(p.nearestDistance < 600);
    }

    @Test
    public void routeProgress_offToTheSide() {
        List<StopPoint> stops = lineStops(false);
        AlarmLogic.Progress p = AlarmLogic.routeProgress(stops, latAtKm(2.0), 127.05);
        assertTrue(p.valid);
        assertEquals(2.0, p.index, 0.1);
    }

    @Test
    public void triggerByProgress_1stopBefore() {
        List<StopPoint> stops = lineStops(false);
        int alight = 3;
        // 2km 지점(C역) 도착 전까지는 1역 전 알림 아님
        AlarmLogic.Progress before = AlarmLogic.routeProgress(stops, latAtKm(1.5), 127.0);
        assertFalse(AlarmLogic.shouldTriggerByProgress(before, alight, 1));
        // 2.0km(C역) 부근부터 발화
        AlarmLogic.Progress atC = AlarmLogic.routeProgress(stops, latAtKm(1.9), 127.0);
        assertTrue(AlarmLogic.shouldTriggerByProgress(atC, alight, 1));
    }

    @Test
    public void triggerByProgress_2and3stopsBefore() {
        List<StopPoint> stops = lineStops(false);
        int alight = 3;
        AlarmLogic.Progress p1 = AlarmLogic.routeProgress(stops, latAtKm(1.0), 127.0); // B역(2역 전)
        assertTrue(AlarmLogic.shouldTriggerByProgress(p1, alight, 2));
        // 3역 전 기준: 3개 역짜리 구간에서는 출발역(0)이 3역 전 → 출발 직후에도 발화
        assertTrue(AlarmLogic.shouldTriggerByProgress(p1, alight, 3));
        AlarmLogic.Progress p0 = AlarmLogic.routeProgress(stops, latAtKm(0.1), 127.0);
        assertTrue(AlarmLogic.shouldTriggerByProgress(p0, alight, 3));

        // 4개 역짜리 구간(A-B-C-D-E, alight=4)에서 3역 전은 index 1(B) → 그 전에는 발화하지 않음
        double step = 1000.0 / 110540.0;
        List<StopPoint> five = new ArrayList<>();
        String[] names = {"A", "B", "C", "D", "E"};
        for (int i = 0; i < 5; i++) five.add(new StopPoint(names[i], 37.5 - i * step, 127.0, "i" + i));
        AlarmLogic.Progress half = AlarmLogic.routeProgress(five, latAtKm(0.5), 127.0);
        assertFalse(AlarmLogic.shouldTriggerByProgress(half, 4, 3));
        AlarmLogic.Progress atB = AlarmLogic.routeProgress(five, latAtKm(0.9), 127.0);
        assertTrue(AlarmLogic.shouldTriggerByProgress(atB, 4, 3));
    }

    @Test
    public void triggerByGeofence_radius() {
        List<StopPoint> stops = lineStops(false);
        // 2역 전(B역, index 1) 반경 400m 안
        double latNearB = latAtKm(1.0) + 0.002; // 약 220m 북쪽
        assertTrue(AlarmLogic.shouldTriggerByGeofence(stops, latNearB, 127.0, 3, 2, 400));
        assertFalse(AlarmLogic.shouldTriggerByGeofence(stops, latAtKm(2.5), 127.0, 3, 2, 400));
    }

    @Test
    public void evaluate_combinesProgressAndGeofence() {
        List<StopPoint> stops = lineStops(false);
        AlarmLogic.Progress far = AlarmLogic.routeProgress(stops, latAtKm(0.0), 127.0);
        assertFalse(AlarmLogic.evaluate(far, stops, latAtKm(0.0), 127.0, 3, 1, 250));
        assertTrue(AlarmLogic.evaluate(far, stops, latAtKm(2.0), 127.0, 3, 1, 250));
    }

    @Test
    public void expressTriggerIndex_countsExpressStopsOnly() {
        List<StopPoint> stops = lineStops(true); // express: A(0), C(2) 만, D(3)는 비급행
        RouteLeg leg = new RouteLeg();
        leg.stops = stops;
        // 도착역 D가 급행 정차역이 아니면 -1
        assertEquals(-1, AlarmLogic.expressTriggerIndex(leg, 1));
        // 도착역을 C(2, 급행)로 바꾸면
        leg.stops = stops.subList(0, 3); // A, B, C(express)
        assertEquals(0, AlarmLogic.expressTriggerIndex(leg, 1)); // 1번째 급행 전 = A(0)
    }

    @Test
    public void withinAlightRadius_busGpsOnly() {
        List<StopPoint> stops = lineStops(false);
        RouteLeg bus = new RouteLeg();
        bus.type = RouteLeg.TYPE_BUS;
        bus.stops = stops.subList(0, 2);
        assertTrue(AlarmLogic.withinAlightRadius(bus, latAtKm(1.0) + 0.0005, 127.0, 200)); // ~55m
        assertFalse(AlarmLogic.withinAlightRadius(bus, latAtKm(0.5), 127.0, 200)); // ~550m
    }

    @Test
    public void announcements_matchRequestedKoreanExamples() {
        RouteLeg line2 = new RouteLeg();
        line2.type = RouteLeg.TYPE_SUBWAY;
        line2.lineName = "2호선";
        assertEquals("곧 환승역입니다. 다음 역은 구로역입니다. 2호선으로 갈아타세요.",
                AlarmLogic.buildAnnouncement(true, 1, "구로", false, line2));
        assertEquals("곧 도착역입니다. 다음 역은 서울역입니다.",
                AlarmLogic.buildAnnouncement(false, 1, "서울", false, null));

        RouteLeg line1 = new RouteLeg();
        line1.type = RouteLeg.TYPE_SUBWAY;
        line1.lineName = "1호선";
        assertEquals("곧 환승 정류장입니다. 1정류장 전입니다. 다음 병점역에서 1호선으로 갈아타세요.",
                AlarmLogic.buildAnnouncement(true, 1, "병점역", true, line1));
        assertEquals("곧 하차 정류장입니다. 다음 정류장은 병점역입니다.",
                AlarmLogic.buildAnnouncement(false, 1, "병점역", true, null));
        assertEquals("2개 역 뒤에 도착역 서울역입니다.",
                AlarmLogic.buildAnnouncement(false, 2, "서울", false, null));
        assertEquals("3개 역 뒤에 환승역 구로역입니다. 2호선으로 갈아타세요.",
                AlarmLogic.buildAnnouncement(true, 3, "구로", false, line2));
    }

    @Test
    public void busNextLegInstruction() {
        RouteLeg bus = new RouteLeg();
        bus.type = RouteLeg.TYPE_BUS;
        bus.routeName = "1000";
        assertEquals("1000번 버스로 갈아타세요.", AlarmLogic.transferInstruction(bus));
        assertEquals("1000번 버스로 갈아타세요.", AlarmLogic.transferInstruction(bus).replace("1000번", "1000번"));
    }

    @Test
    public void effectiveThreshold_capsAtAlightIndex() {
        assertEquals(1, AlarmLogic.effectiveThreshold(3, 1));
        assertEquals(2, AlarmLogic.effectiveThreshold(3, 2));
        assertEquals(3, AlarmLogic.effectiveThreshold(3, 5));
        assertEquals(2, AlarmLogic.triggerStopIndex(4, 2));
        assertEquals(0, AlarmLogic.triggerStopIndex(1, 3));
    }
}
