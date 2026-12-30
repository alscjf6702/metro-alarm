package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.AlarmGate;
import com.mincheol.metrobusalarm.core.AlarmLogic;
import com.mincheol.metrobusalarm.core.ArrivalAutoStopController;
import com.mincheol.metrobusalarm.core.StatusFormatter;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * v2.7 회귀 테스트 — 도착역 도착 알림 + 도착 후 10초 무동작 자동 종료.
 *
 *  1) AlarmGate: 사전 알림(pre_arrival)과 도착 알림(arrival) 잠금 분리 — 각각 구간당 1회,
 *     도착 알림은 사전 알림 뒤에만 가능(출발역 즉시 발화 차단), nextLeg/jumpTo 에서 둘 다 초기화
 *  2) AlarmLogic: 도착 판정(실시간 열차 도착역 / GPS 반경 / 진행률) · 버스 도착 판정 · 도착 TTS 문구
 *  3) ArrivalAutoStopController: 정확히 10초 무동작 종료 · 움직임(가속도/GPS/사용자 조작) 시 리셋 ·
 *     센서 미지원 폴백 · 안전 상한(3분) · 도착역 400m 이탈 종료
 *  4) StatusFormatter: "{역명} 도착 · 내리세요" · 카운트다운 · 자동 종료 완료 문구
 *  5) 서비스/화면 배선: 최종 도착역에서만 타이머 가동(환승역 제외), 센서 폴백, ACTION_EXTEND
 *  6) 버전 2.7 / 27
 */
public class RegressionV27Test {

    private static String readFile(String relative) throws Exception {
        File f = new File(relative);
        if (!f.exists()) f = new File("app/" + relative);
        assertTrue("파일을 찾지 못했습니다: " + relative, f.exists());
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
    }

    private static String stripComments(String s) {
        String noBlock = s.replaceAll("(?s)/\\*.*?\\*/", " ");
        StringBuilder sb = new StringBuilder();
        for (String line : noBlock.split("\n", -1)) {
            int idx = line.indexOf("//");
            if (idx >= 0 && (idx == 0 || line.charAt(idx - 1) != ':')) line = line.substring(0, idx);
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 위도 37.5에서 남쪽으로 1km 간격의 역 5개 (A-B-C-D-E) — alight = 4(E). */
    private static List<StopPoint> lineStops() {
        List<StopPoint> stops = new ArrayList<>();
        double step = 1000.0 / 110540.0;
        String[] names = {"A", "B", "C", "D", "E"};
        for (int i = 0; i < 5; i++) {
            stops.add(new StopPoint(names[i], 37.5 - i * step, 127.0, "id" + i));
        }
        return stops;
    }

    private static RouteLeg subwayLeg() {
        RouteLeg leg = new RouteLeg();
        leg.type = RouteLeg.TYPE_SUBWAY;
        leg.lineName = "1호선";
        leg.apiLineName = "1호선";
        leg.subwayId = 1001;
        leg.fromName = "A";
        leg.toName = "E";
        leg.stops = lineStops();
        leg.fromLat = leg.stops.get(0).lat;
        leg.fromLng = leg.stops.get(0).lng;
        leg.toLat = leg.stops.get(4).lat;
        leg.toLng = leg.stops.get(4).lng;
        return leg;
    }

    private static RouteLeg busLeg(String toName) {
        RouteLeg leg = new RouteLeg();
        leg.type = RouteLeg.TYPE_BUS;
        leg.routeName = "1000";
        leg.fromName = "병점역후문";
        leg.toName = toName;
        StopPoint a = new StopPoint("병점역후문", 37.20, 127.03, "b0");
        StopPoint b = new StopPoint(toName, 37.21, 127.03, "b1");
        leg.stops.add(a);
        leg.stops.add(b);
        leg.toLat = b.lat;
        leg.toLng = b.lng;
        return leg;
    }

    // ================= 1. AlarmGate: 사전/도착 알림 잠금 분리 =================

    @Test
    public void gate_arrivalRequiresPreArrivalFirst() {
        AlarmGate g = new AlarmGate();
        assertFalse("사전 알림 전에는 도착 알림 불가", g.canFireArrival());
        assertFalse("사전 알림 전 도착 발화 거부", g.markArrivalFired());
        assertFalse(g.isArrivalFired());
        assertFalse(g.isArrivalAlarming());

        assertTrue("사전 알림 1회 발화", g.markFired());
        assertTrue(g.isAlarming());
        assertTrue("사전 알림 뒤 도착 알림 가능", g.canFireArrival());
    }

    @Test
    public void gate_preArrivalAndArrival_fireOnceEach() {
        AlarmGate g = new AlarmGate();
        assertTrue(g.markFired());
        assertFalse("사전 알림 두 번째 발화 거부", g.markFired());

        // 사전 알림이 아직 울리는 중이어도 도착하면 도착 알림으로 전환된다
        assertTrue(g.markArrivalFired());
        assertTrue(g.isArrivalFired());
        assertTrue(g.isArrivalAlarming());
        assertFalse("도착 알림 발화 시 사전 알림 표시 상태는 내려간다", g.isAlarming());
        assertTrue(g.isAnyAlarming());
        assertFalse("도착 알림 두 번째 발화 거부", g.markArrivalFired());
        assertFalse(g.canFireArrival());

        // 사전 알림 재발화도 여전히 거부
        assertFalse(g.markFired());
    }

    @Test
    public void gate_dismissArrival_keepsLock() {
        AlarmGate g = new AlarmGate();
        g.markFired();
        g.markArrivalFired();
        g.dismissArrival();
        assertFalse(g.isArrivalAlarming());
        assertTrue("도착 알림을 꺼도 발화 기록은 유지", g.isArrivalFired());
        assertFalse("같은 구간에서 도착 알림 재발화 금지", g.markArrivalFired());
    }

    @Test
    public void gate_nextLegAndJumpTo_resetBothLocks() {
        AlarmGate g = new AlarmGate();
        g.markFired();
        g.markArrivalFired();
        g.nextLeg();
        assertEquals(1, g.legIndex());
        assertFalse(g.isFired());
        assertFalse(g.isArrivalFired());
        assertFalse(g.isArrivalAlarming());
        assertFalse("다음 구간에서도 사전 알림이 먼저", g.canFireArrival());
        assertTrue(g.markFired());
        assertTrue("다음 구간 도착 알림 가능", g.markArrivalFired());

        g.jumpTo(3);
        assertEquals(3, g.legIndex());
        assertFalse(g.isFired());
        assertFalse(g.isArrivalFired());
        assertTrue(g.canFire());
        assertFalse(g.canFireArrival());

        g.reset();
        assertEquals(0, g.legIndex());
        assertFalse(g.isFired());
        assertFalse(g.isArrivalFired());
    }

    // ================= 2. AlarmLogic: 도착 판정 · 문구 =================

    @Test
    public void arrival_liveTrainAtDestination_isArrived() {
        int alight = 4;
        // 실시간 열차가 아직 3역(D)에 있으면 도착 아님
        assertFalse(AlarmLogic.hasArrivedSubway(alight, true, 3, -1.0, -1.0, 400.0));
        // 실시간 열차가 도착역(E, index 4)에 도착 → 도착
        assertTrue(AlarmLogic.hasArrivedSubway(alight, true, 4, -1.0, -1.0, 400.0));
        // 열차가 그 이후 역이어도(놓침) 도착으로 1회 처리
        assertTrue(AlarmLogic.hasArrivedSubway(alight, true, 5, -1.0, -1.0, 400.0));
        // 오래된(신선하지 않은) 실시간 위치는 무시
        assertFalse(AlarmLogic.hasArrivedSubway(alight, false, 4, -1.0, -1.0, 400.0));
    }

    @Test
    public void arrival_gpsRadius_orProgressNearAlight() {
        int alight = 4;
        // GPS가 도착역 반경 400m 안
        assertTrue(AlarmLogic.hasArrivedSubway(alight, false, -1, -1.0, 399.0, 400.0));
        assertFalse(AlarmLogic.hasArrivedSubway(alight, false, -1, -1.0, 401.0, 400.0));
        // GPS 진행률이 도착역 0.05역 이내
        assertTrue(AlarmLogic.hasArrivedSubway(alight, false, -1, 3.95, -1.0, 400.0));
        assertFalse(AlarmLogic.hasArrivedSubway(alight, false, -1, 3.90, -1.0, 400.0));
        // 도착역 1역 전(D역, index 3)에 서 있으면 아직 도착 아님
        assertFalse(AlarmLogic.hasArrivedSubway(alight, false, -1, 3.0, 1200.0, 400.0));
    }

    @Test
    public void arrival_atOrigin_neverFiresArrival() {
        // 출발역(진행률 0, 도착역에서 멂)에서는 어떤 조건으로도 도착 알림이 울리지 않는다
        assertFalse(AlarmLogic.hasArrivedSubway(4, false, 0, 0.0, 4000.0, 400.0));
        assertFalse(AlarmLogic.hasArrivedBus(4, false, 2, 0.0, 4000.0, 200.0));
        // 1정류장짜리(비정상) 구간은 반경 안일 때만
        assertFalse(AlarmLogic.hasArrivedSubway(0, true, 0, 0.0, -1.0, 400.0));
        assertTrue(AlarmLogic.hasArrivedSubway(0, false, -1, -1.0, 100.0, 400.0));
    }

    @Test
    public void arrival_busArrivalConditions() {
        int alight = 4;
        assertTrue("실시간 버스가 하차 정류장 도착(locationNo 0)", AlarmLogic.hasArrivedBus(alight, true, 0, -1.0, -1.0, 200.0));
        assertFalse("1정류장 전(locationNo 1)은 아직", AlarmLogic.hasArrivedBus(alight, true, 1, -1.0, -1.0, 200.0));
        assertTrue("GPS 반경 200m 안", AlarmLogic.hasArrivedBus(alight, false, -1, -1.0, 150.0, 200.0));
        assertTrue("GPS 진행률 3.96", AlarmLogic.hasArrivedBus(alight, false, -1, 3.96, -1.0, 200.0));
        assertFalse(AlarmLogic.hasArrivedBus(alight, false, -1, 3.5, 600.0, 200.0));
    }

    /**
     * 시나리오: 출발역(A) → 전 역 알림(D) → 도착역(E) 도착 알림 순서.
     * 게이트(AlarmGate)와 판정 로직(AlarmLogic)을 함께 돌려 순서와 1회 제한을 검증한다.
     */
    @Test
    public void sequence_preArrivalThenArrival_onceEach() {
        RouteLeg leg = subwayLeg();
        int alight = leg.alightIndex();
        int threshold = 1;
        AlarmGate gate = new AlarmGate();
        int preCount = 0, arrivalCount = 0;

        double[] kmProgress = {0.0, 0.5, 2.0, 2.95, 3.5, 4.0, 4.0, 4.0};
        for (double km : kmProgress) {
            double lat = 37.5 - (km / 110.54);
            AlarmLogic.Progress p = AlarmLogic.routeProgress(leg.stops, lat, 127.0);
            double distToAlight = SubwayRepository.haversineMeters(lat, 127.0, leg.toLat, leg.toLng);

            // 사전 알림: 기존 로직 그대로
            if (gate.canFire() && AlarmLogic.shouldTriggerByProgress(p, alight, threshold)) {
                if (gate.markFired()) preCount++;
            }
            // 도착 알림: 사전 알림이 발화된 뒤에만
            if (gate.canFireArrival() && AlarmLogic.hasArrivedSubway(alight, false, -1, p.index, distToAlight, 250.0)) {
                if (gate.markArrivalFired()) arrivalCount++;
            }
        }
        assertEquals("사전 알림은 1회", 1, preCount);
        assertEquals("도착 알림은 1회", 1, arrivalCount);
        assertTrue(gate.isArrivalFired());
    }

    @Test
    public void announcement_arrivalTexts() {
        RouteLeg next = subwayLeg();
        next.lineName = "2호선";
        assertEquals("도착역 병점역에 도착했습니다. 지금 내려 주세요.",
                AlarmLogic.buildArrivalAnnouncement(false, "병점", false, null));
        assertEquals("도착역 서울역에 도착했습니다. 지금 내려 주세요.",
                AlarmLogic.buildArrivalAnnouncement(false, "서울역", false, null));
        assertEquals("도착 정류장 병점역후문에 도착했습니다. 지금 내려 주세요.",
                AlarmLogic.buildArrivalAnnouncement(false, "병점역후문", true, null));
        assertEquals("환승역 신길역에 도착했습니다. 2호선으로 갈아타세요.",
                AlarmLogic.buildArrivalAnnouncement(true, "신길", false, next));
        assertEquals("환승 정류장 병점역에 도착했습니다. 2호선으로 갈아타세요.",
                AlarmLogic.buildArrivalAnnouncement(true, "병점역", true, next));
    }

    // ================= 3. ArrivalAutoStopController =================

    private static final double[] STATION = {37.5, 127.0}; // 위도 37.5 기준

    private static ArrivalAutoStopController armed(long now) {
        ArrivalAutoStopController c = new ArrivalAutoStopController();
        c.arm(now, true, STATION[0], STATION[1]);
        return c;
    }

    /** 위도 37.5에서 남쪽(또는 북쪽)으로 meters 만큼 떨어진 좌표. */
    private static double latOffset(double meters) {
        return 37.5 + meters / 110540.0;
    }

    @Test
    public void autostop_quietTimeout_exactlyAfter10Seconds() {
        ArrivalAutoStopController c = armed(1_000L);
        assertTrue(c.isArmed());
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.evaluateStop(1_000L + 9_999L));
        assertFalse(c.shouldStop());
        assertEquals("10초 시점에 10초 무동작 자동 종료",
                ArrivalAutoStopController.StopReason.QUIET_TIMEOUT, c.evaluateStop(1_000L + 10_000L));
        assertTrue(c.shouldStop());
        // 일단 결정되면 유지(latched)
        assertEquals(ArrivalAutoStopController.StopReason.QUIET_TIMEOUT, c.evaluateStop(1_000L + 11_000L));
    }

    @Test
    public void autostop_motionResetsTimer_onlyAboveThreshold() {
        ArrivalAutoStopController c = armed(0L);
        // 임계 미만(1.19 m/s²)은 무시
        assertFalse("임계 미만 선형 가속도는 무시", c.onMotion(5_000L, 1.19f, true));
        assertEquals("임계 미만은 리셋 안 함", 0L, c.lastActivityMs());
        assertEquals(ArrivalAutoStopController.StopReason.QUIET_TIMEOUT, c.evaluateStop(10_000L));
        assertTrue(c.shouldStop());

        // 새로 arm: 임계 이상(1.2 m/s²)이면 타이머 리셋
        c.arm(0L, true, STATION[0], STATION[1]);
        assertTrue(c.onMotion(7_000L, 1.2f, true));
        assertEquals(7_000L, c.lastActivityMs());
        assertEquals(1, c.activityResets());
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.evaluateStop(16_999L));
        assertEquals(ArrivalAutoStopController.StopReason.QUIET_TIMEOUT, c.evaluateStop(17_000L));
    }

    @Test
    public void autostop_accelerometerDeltaHasOwnThreshold() {
        ArrivalAutoStopController c = armed(0L);
        // 가속도계 델타 모드는 임계 2.0 m/s²: 선형 임계(1.2) 이상이어도 델타 모드에선 무시
        assertFalse(c.onMotion(3_000L, 1.9f, false));
        assertTrue(c.onMotion(4_000L, 2.0f, false));
        assertEquals(4_000L, c.lastActivityMs());
    }

    @Test
    public void autostop_userInteractionResetsTimer() {
        ArrivalAutoStopController c = armed(0L);
        assertTrue("＋10초 연장 버튼 조작 → 리셋", c.onUserInteraction(9_500L));
        assertEquals(9_500L, c.lastActivityMs());
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.evaluateStop(19_000L));
        assertEquals(ArrivalAutoStopController.StopReason.QUIET_TIMEOUT, c.evaluateStop(19_500L));
    }

    @Test
    public void autostop_gpsMovement_resetsTimer_ignoresSmallOrInaccurate() {
        ArrivalAutoStopController c = armed(0L);
        // 첫 픽스: 기준점만 잡고 리셋 없음
        assertFalse(c.onLocation(2_000L, STATION[0], STATION[1], 10.0));
        assertEquals(0L, c.lastActivityMs());
        // 10m 이동(정확도 10m → 임계 15m): 리셋 안 함
        assertFalse(c.onLocation(4_000L, latOffset(10.0), STATION[1], 10.0));
        assertEquals(0L, c.lastActivityMs());
        // 14m 이동: 여전히 임계 미만
        assertFalse(c.onLocation(5_000L, latOffset(14.0), STATION[1], 10.0));
        // 16m 이동: 의미 있는 이동 → 리셋 + 기준점 갱신
        assertTrue(c.onLocation(6_000L, latOffset(16.0), STATION[1], 10.0));
        assertEquals(6_000L, c.lastActivityMs());
        assertEquals(1, c.activityResets());
        // 정확도가 나쁜 픽스(>60m)는 무시
        assertFalse(c.onLocation(7_000L, latOffset(80.0), STATION[1], 80.0));
        // 정확도 25m면 임계가 25m로 커진다: 20m 이동은 무시, 26m 이동은 리셋
        assertFalse(c.onLocation(8_000L, latOffset(16.0 + 20.0), STATION[1], 25.0));
        assertTrue(c.onLocation(9_000L, latOffset(16.0 + 26.0), STATION[1], 25.0));
        assertEquals(9_000L, c.lastActivityMs());
    }

    @Test
    public void autostop_movedAwayFromStation_stopsImmediately() {
        ArrivalAutoStopController c = armed(0L);
        // 도착역에서 390m: 아직 종료 아님
        assertFalse(c.onLocation(3_000L, latOffset(390.0), STATION[1], 10.0));
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.stopReason());
        // 410m: 즉시 MOVED_AWAY
        assertTrue(c.onLocation(4_000L, latOffset(410.0), STATION[1], 10.0));
        assertEquals(ArrivalAutoStopController.StopReason.MOVED_AWAY, c.stopReason());
        assertEquals(ArrivalAutoStopController.StopReason.MOVED_AWAY, c.evaluateStop(5_000L));
    }

    @Test
    public void autostop_maxWaitCap_3Minutes_evenWithContinuousMotion() {
        ArrivalAutoStopController c = armed(0L);
        // 5초마다 계속 움직임 → 10초 무동작은 없지만
        for (long t = 5_000L; t < 180_000L; t += 5_000L) {
            assertTrue(c.onMotion(t, 3.0f, true));
            assertEquals(ArrivalAutoStopController.StopReason.NONE, c.evaluateStop(t));
        }
        assertTrue(c.onMotion(179_000L, 3.0f, true));
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.evaluateStop(179_999L));
        // 안전 상한: 도착 알림 후 3분에 MAX_WAIT
        assertEquals(ArrivalAutoStopController.StopReason.MAX_WAIT, c.evaluateStop(180_000L));
    }

    @Test
    public void autostop_withoutSensor_stillStopsByTimer() {
        // 센서가 없는 기기: onMotion 호출이 전혀 없어도 10초 타이머로 자동 종료된다
        ArrivalAutoStopController c = armed(100L);
        assertEquals(0, c.activityResets());
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.evaluateStop(10_099L));
        assertEquals(ArrivalAutoStopController.StopReason.QUIET_TIMEOUT, c.evaluateStop(10_100L));
    }

    @Test
    public void autostop_countdown_and_resetState() {
        ArrivalAutoStopController c = armed(0L);
        assertEquals(10, c.remainingSeconds(0L));
        assertEquals(10, c.remainingSeconds(1L));
        assertEquals(9, c.remainingSeconds(1_001L));
        assertEquals(1, c.remainingSeconds(9_001L));
        assertEquals(0, c.remainingSeconds(10_000L));
        assertEquals(ArrivalAutoStopController.QUIET_TIMEOUT_MS, c.quietRemainingMs(0L));
        assertEquals(ArrivalAutoStopController.MAX_WAIT_MS, c.maxWaitRemainingMs(0L));

        c.reset();
        assertFalse(c.isArmed());
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.evaluateStop(999_999L));
        assertFalse(c.onMotion(1_000L, 9.0f, true));
        assertFalse(c.onUserInteraction(1_000L));
        assertFalse(c.onLocation(1_000L, latOffset(500.0), STATION[1], 5.0));
    }

    @Test
    public void autostop_unknownStation_skipsMovedAwayCheck() {
        // 도착역 좌표가 없으면(0,0) 멀어짐 종료는 건너뛰고 타이머·이동만으로 동작
        ArrivalAutoStopController c = new ArrivalAutoStopController();
        c.arm(0L, false, 0.0, 0.0);
        assertFalse(c.onLocation(2_000L, latOffset(3000.0), STATION[1], 10.0));
        assertEquals(ArrivalAutoStopController.StopReason.NONE, c.stopReason());
    }

    // ================= 4. StatusFormatter =================

    @Test
    public void formatter_arrivalTitle_countdown_andStopMessage() {
        assertEquals("병점역 도착 · 내리세요", StatusFormatter.arrivalTitle("병점", false, false, ""));
        assertEquals("서울역 도착 · 내리세요", StatusFormatter.arrivalTitle("서울역", false, false, ""));
        assertEquals("병점역후문 정류장 도착 · 내리세요", StatusFormatter.arrivalTitle("병점역후문", true, false, ""));
        assertEquals("신길역 도착 · 1호선으로 갈아타세요.",
                StatusFormatter.arrivalTitle("신길", false, true, "1호선으로 갈아타세요."));
        assertEquals("⏳ 8초 후 자동 종료 · 움직이면 다시 10초", StatusFormatter.arrivalCountdownLine(8));
        assertEquals("⏳ 10초 후 자동 종료", StatusFormatter.arrivalCountdownShort(10));
        assertEquals("병점역 도착 후 10초간 움직임이 없어 알림을 자동 종료했어요.",
                StatusFormatter.autoStopMessage("병점역", "QUIET_TIMEOUT"));
        assertTrue(StatusFormatter.autoStopMessage("병점역", "MAX_WAIT").contains("3분"));
        assertTrue(StatusFormatter.autoStopMessage("병점역", "MOVED_AWAY").contains("400m"));
    }

    @Test
    public void formatter_arrivalLines_surviveBannerStatus() {
        // 도착 알림 문구는 배너 본문에서 ⏱/📍 필터에 지워지지 않고 그대로 보인다
        String status = "병점역 도착 · 내리세요\n" + StatusFormatter.arrivalCountdownLine(7);
        String body = StatusFormatter.bannerStatus(status);
        assertTrue(body.contains("병점역 도착 · 내리세요"));
        assertTrue(body.contains("7초 후 자동 종료"));
        assertEquals("도착 문구 1번", 1, count(body, "병점역 도착 · 내리세요"));
    }

    private static int count(String s, String needle) {
        int c = 0, i = 0;
        while ((i = s.indexOf(needle, i)) >= 0) { c++; i += needle.length(); }
        return c;
    }

    // ================= 5. 서비스·화면 배선 정적 검증 =================

    @Test
    public void service_wiresArrivalAlert_andAutoStopOnlyOnFinalLeg() throws Exception {
        String raw = readFile("src/main/java/com/mincheol/metrobusalarm/AlarmForegroundService.java");
        String svc = stripComments(raw);
        assertTrue("도착 알림 발화 메서드", svc.contains("private void fireArrivalAlarm("));
        assertTrue("도착 판정 메서드", svc.contains("private boolean isArrivedAtAlight("));
        assertTrue("AlarmLogic 도착 판정 사용", svc.contains("AlarmLogic.hasArrivedSubway(") && svc.contains("AlarmLogic.hasArrivedBus("));
        assertTrue("도착 TTS 문구", svc.contains("AlarmLogic.buildArrivalAnnouncement("));
        assertTrue("도착 알림 잠금", svc.contains("gate.markArrivalFired()"));
        // 최종 도착역에서만 타이머 가동: autoStop.arm 은 if (lastLeg) 블록 안에서 딱 한 번
        assertTrue("최종 도착역에서만 autoStop.arm", raw.matches("(?s).*if \\(lastLeg\\) \\{\\s*(//[^\\n]*)?\\s*autoStop\\.arm\\(.*"));
        assertEquals("autoStop.arm 호출은 1곳뿐", 1, count(svc, "autoStop.arm("));
        assertTrue("환승역(autoNext)에서는 다음 구간으로", svc.contains("if (!lastLeg && prefs.isAutoNextLeg())"));
        // 10초 카운트다운 → 자동 종료 → stopSelf
        assertTrue("카운트다운 러너블", svc.contains("arrivalCountdownRunnable"));
        assertTrue("자동 종료 시 evaluateStop", svc.contains("autoStop.evaluateStop(now)"));
        assertTrue("자동 종료 처리", svc.contains("private void performAutoStop("));
        assertTrue("자동 종료 완료 알림", svc.contains("notifyAutoStopped(") && svc.contains("NOTIF_DONE"));
        assertTrue("자동 종료가 stopEverything 호출", svc.contains("stopEverything();\n        AlarmState.status = msg;"));
        // 움직임 감지: 선형 가속도 우선 + 가속도계 델타 폴백 + try/catch
        assertTrue("TYPE_LINEAR_ACCELERATION 우선", svc.contains("Sensor.TYPE_LINEAR_ACCELERATION"));
        assertTrue("TYPE_ACCELEROMETER 폴백", svc.contains("Sensor.TYPE_ACCELEROMETER"));
        assertTrue("센서 미지원(null) 폴백", svc.contains("if (s == null) return;"));
        assertTrue("센서 등록 해제", svc.contains("unregisterListener(motionListener)"));
        // GPS 이동/이탈 감지
        assertTrue("GPS 위치로 자동 종료 판정", svc.contains("autoStop.onLocation(now, location.getLatitude()"));
        // 사용자 연장 버튼
        assertTrue("ACTION_EXTEND", svc.contains("ACTION_EXTEND") && svc.contains("autoStop.onUserInteraction(now)"));
        // 도착 알림 중에는 실시간 폴링 중단
        assertTrue("도착 알림 중 폴링 중단", svc.contains("!gate.isArrivalAlarming() && now - lastLivePollMs"));
        // 카운트다운 동안 화면 꺼짐(도즈)에도 타이머가 돌도록 partial wake lock
        assertTrue("카운트다운 wake lock", svc.contains("PowerManager.PARTIAL_WAKE_LOCK") && svc.contains("releaseArrivalWakeLock()"));
        // 도착 알림 제목·문구
        assertTrue("도착 제목 포맷터", svc.contains("StatusFormatter.arrivalTitle("));
        assertTrue("카운트다운 포맷터", svc.contains("StatusFormatter.arrivalCountdownLine("));
        assertTrue("완료 문구 포맷터", svc.contains("StatusFormatter.autoStopMessage("));
    }

    @Test
    public void stateAndUi_exposeArrivalStatus_andStrings() throws Exception {
        String state = readFile("src/main/java/com/mincheol/metrobusalarm/core/AlarmState.java");
        assertTrue(state.contains("arrivalActive"));
        assertTrue(state.contains("arrivalTitle"));
        assertTrue(state.contains("arrivalDetail"));
        assertTrue(state.contains("arrivalCountdownSec"));
        String main = stripComments(readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java"));
        assertTrue("배너 도착 알림 표시", main.contains("AlarmState.arrivalActive"));
        assertTrue("도착 알림 배지", main.contains("🚏 도착 알림"));
        assertTrue("컴팩트 배너 카운트다운", main.contains("StatusFormatter.arrivalCountdownShort(arrivalSec)"));
        String strings = readFile("src/main/res/values/strings.xml");
        assertTrue("연장 버튼 문자열", strings.contains("name=\"action_extend\"") && strings.contains("10초 연장"));
        // 기존 권한 그대로 (센서는 별도 권한 불필요)
        String manifest = readFile("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains("FOREGROUND_SERVICE_LOCATION"));
        assertFalse(manifest.contains("BODY_SENSORS"));
    }

    @Test
    public void coreClasses_haveNoAndroidImports() throws Exception {
        for (String rel : new String[]{
                "src/main/java/com/mincheol/metrobusalarm/core/ArrivalAutoStopController.java",
                "src/main/java/com/mincheol/metrobusalarm/core/AlarmGate.java",
                "src/main/java/com/mincheol/metrobusalarm/core/AlarmLogic.java",
                "src/main/java/com/mincheol/metrobusalarm/core/StatusFormatter.java"}) {
            String src = stripComments(readFile(rel));
            assertFalse(rel + " 은 순수 자바여야 한다", src.contains("import android."));
        }
    }

    @Test
    public void version_is27_code27() {
        assertEquals("2.7", BuildConfig.VERSION_NAME);
        assertEquals(27, BuildConfig.VERSION_CODE);
    }
}
