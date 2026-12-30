package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.EtaCalculator;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * v2.2: 환승역까지 / 도착역까지 남은 시간(ETA) 계산 테스트.
 * 일반·급행 구분, 환승 도보 여유, 이미 환승역을 지난 경우, 버스 구간 단위를 검증한다.
 */
public class EtaCalculatorTest {

    private static RouteLeg subwayLeg(String lineName, String from, String to, int stops) {
        RouteLeg l = new RouteLeg();
        l.type = RouteLeg.TYPE_SUBWAY;
        l.lineName = lineName;
        l.fromName = from;
        l.toName = to;
        for (int i = 0; i < stops; i++) {
            l.stops.add(new StopPoint(i == 0 ? from : (i == stops - 1 ? to : from + i), 37.5 + i * 0.01, 127.0, ""));
        }
        return l;
    }

    private static RouteLeg busLeg(String route, String from, String to, int stops) {
        RouteLeg l = new RouteLeg();
        l.type = RouteLeg.TYPE_BUS;
        l.routeName = route;
        l.lineName = route;
        l.fromName = from;
        l.toName = to;
        for (int i = 0; i < stops; i++) {
            l.stops.add(new StopPoint(i == 0 ? from : (i == stops - 1 ? to : from + i), 37.5 + i * 0.01, 127.0, ""));
        }
        return l;
    }

    /** 여의도 → 신길 (5호선, 1정거장) → 병점 (1호선, 11개 역 = 10정거장). */
    private static List<RouteLeg> route() {
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(subwayLeg("5호선", "여의도", "신길", 2));
        legs.add(subwayLeg("1호선", "신길", "병점", 11));
        return legs;
    }

    @Test
    public void atOrigin_transferAndDestMinutesIncludeTransferWalk() {
        EtaCalculator.Eta e = EtaCalculator.calculate(route(), 0, 0, false);
        assertTrue(e.valid);
        assertTrue(e.hasTransfer);
        assertFalse(e.transferPassed);
        assertEquals(1, e.transferStops);
        assertEquals(2, e.transferMinutes); // 1정거장 × 2분
        // 1정거장(120초) + 환승 도보(210초) + 10정거장(1200초) = 1530초 → 25.5분 → 올림 26분
        assertEquals(11, e.destStops);
        assertEquals(26, e.destMinutes);

        RouteLeg cur = route().get(0);
        assertEquals("환승역까지 약 2분 (1정거장)", EtaCalculator.transferText(e, cur));
        assertEquals("도착역까지 약 26분 (11정거장)", EtaCalculator.destText(e, cur));
    }

    @Test
    public void expressTrain_isFasterThanNormal() {
        // 10정거장 남은 1호선 단일 구간
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(subwayLeg("1호선", "병점", "서울", 21)); // 20정거장
        EtaCalculator.Eta normal = EtaCalculator.calculate(legs, 0, 10, false);
        EtaCalculator.Eta express = EtaCalculator.calculate(legs, 0, 10, true);
        assertEquals(10, normal.destStops);
        assertEquals(20, normal.destMinutes);   // 1200초
        assertEquals(18, express.destMinutes);  // 1050초 → 17.5분 → 올림 18분
        assertTrue(express.express);
        assertTrue(express.destMinutes < normal.destMinutes);
        assertFalse(normal.hasTransfer);
        assertEquals("", EtaCalculator.transferText(normal, legs.get(0)));
        assertEquals("도착역까지 약 20분 (10정거장)", EtaCalculator.destText(normal, legs.get(0)));
    }

    @Test
    public void atTransferStation_showsArriveTransferAndRemainingDest() {
        EtaCalculator.Eta e = EtaCalculator.calculate(route(), 0, 1, false);
        assertEquals(0, e.transferStops);
        assertEquals(0, e.transferMinutes);
        RouteLeg cur = route().get(0);
        assertEquals("환승역 도착 · 곧 갈아타세요", EtaCalculator.transferText(e, cur));
        // 0정거장 + 환승 도보(210초) + 10정거장(1200초) = 1410초 → 23.5분 → 24분
        assertEquals(10, e.destStops);
        assertEquals(24, e.destMinutes);
    }

    @Test
    public void afterTransfer_transferShowsCompletedAndDestOnlyCountsRest() {
        EtaCalculator.Eta e = EtaCalculator.calculate(route(), 1, 3, false);
        assertTrue(e.transferPassed);
        assertFalse(e.hasTransfer);
        RouteLeg cur = route().get(1);
        assertEquals("환승 완료", EtaCalculator.transferText(e, cur));
        assertEquals(7, e.destStops);
        assertEquals(14, e.destMinutes);
        assertEquals("도착역까지 약 14분 (7정거장)", EtaCalculator.destText(e, cur));
    }

    @Test
    public void atDestination_showsArrived() {
        EtaCalculator.Eta e = EtaCalculator.calculate(route(), 1, 10, false);
        assertEquals(0, e.destStops);
        assertEquals(0, e.destMinutes);
        assertEquals("도착역 도착", EtaCalculator.destText(e, route().get(1)));
    }

    @Test
    public void busLeg_usesStopUnitAndOneMinutePerStop() {
        List<RouteLeg> legs = new ArrayList<>();
        RouteLeg bus = busLeg("1000", "병점역후문", "서울역", 5); // 4정류장
        legs.add(bus);
        EtaCalculator.Eta e = EtaCalculator.calculate(legs, 0, 1, false);
        assertEquals(3, e.destStops);
        assertEquals(3, e.destMinutes); // 3정류장 × 60초
        assertEquals("도착 정류장까지 약 3분 (3정류장)", EtaCalculator.destText(e, bus));
    }

    @Test
    public void invalidInputsReturnInvalid() {
        assertFalse(EtaCalculator.calculate(null, 0, 0, false).valid);
        assertFalse(EtaCalculator.calculate(route(), -1, 0, false).valid);
        assertFalse(EtaCalculator.calculate(route(), 5, 0, false).valid);
        assertEquals(0, EtaCalculator.minutes(0));
        assertEquals(1, EtaCalculator.minutes(1));
        assertEquals(1, EtaCalculator.minutes(60));
        assertEquals(2, EtaCalculator.minutes(61));
        assertEquals("", EtaCalculator.transferText(null, null));
        assertEquals("", EtaCalculator.destText(null, null));
    }
}
