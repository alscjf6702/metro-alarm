package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.AlarmGate;
import com.mincheol.metrobusalarm.core.AlarmLogic;
import com.mincheol.metrobusalarm.core.VibrationPolicy;
import com.mincheol.metrobusalarm.data.ApiKeyPolicy;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * v2.1 버그 회귀 테스트.
 *  1) 진동 무한 반복: 기본 1회(repeat -1) 패턴, 반복 켜도 최대 2회 자동 정지
 *  2) 같은 구간 중복 발화 잠금 (AlarmGate)
 *  3) 1개 역 구간(여의도 → 신길)에서 출발역 정차 중 즉시 발화하지 않도록 출발 게이트
 *  4) API 키 우선순위 (사용자 저장 키 → 빌드 내장 기본 키 → 없음), 상태 문구에 키 원문 미노출
 */
public class RegressionV21Test {

    /** 위도 37.5에서 남쪽으로 1km 간격의 정류장 n개 (여의도 → 신길 형태). */
    private List<StopPoint> stops(int count) {
        List<StopPoint> list = new ArrayList<>();
        double step = 1000.0 / 110540.0;
        for (int i = 0; i < count; i++) {
            list.add(new StopPoint("S" + i, 37.5 - i * step, 127.0, "id" + i));
        }
        return list;
    }

    private double latAtKm(double km) {
        return 37.5 - (km / 110.54);
    }

    private RouteLeg leg(List<StopPoint> s) {
        RouteLeg l = new RouteLeg();
        l.type = RouteLeg.TYPE_SUBWAY;
        l.lineName = "5호선";
        l.stops = s;
        return l;
    }

    // ---------- 1. 진동 ----------

    @Test
    public void vibration_defaultIsSingleShot() {
        assertEquals(-1, VibrationPolicy.repeatIndex(false)); // 반복 없음
        assertEquals(1, VibrationPolicy.cycles(false));
        assertEquals(-1L, VibrationPolicy.autoCancelAfterMs(false));
    }

    @Test
    public void vibration_repeatIsCappedAtTwoCycles() {
        assertEquals(0, VibrationPolicy.repeatIndex(true));
        assertEquals(2, VibrationPolicy.cycles(true));
        assertEquals(VibrationPolicy.singleCycleMs() * 2 + 50L, VibrationPolicy.autoCancelAfterMs(true));
        assertTrue("자동 정지 시간은 2회 재생 직후여야 한다", VibrationPolicy.autoCancelAfterMs(true) < 5000L);
    }

    @Test
    public void vibration_patternIsShortAndWellFormed() {
        long[] p = VibrationPolicy.PATTERN_MS;
        assertNotNull(p);
        assertEquals(0, p.length % 2); // [대기, 진동, 쉼, 진동, ...] 짝수 길이
        assertEquals(0L, p[0]); // 바로 시작
        int pulses = 0;
        for (int i = 1; i < p.length; i += 2) {
            assertTrue("진동 펄스는 양수", p[i] > 0);
            pulses++;
            assertTrue("펄스는 짧게(<=600ms)", p[i] <= 600);
        }
        assertEquals("2~3번 짧은 펄스", 3, pulses);
        assertTrue("1회 재생은 2초 이내", VibrationPolicy.singleCycleMs() <= 2000L);
    }

    // ---------- 2. 중복 발화 잠금 ----------

    @Test
    public void gate_firesOnlyOncePerLegAndResetsOnNextLeg() {
        AlarmGate g = new AlarmGate();
        assertTrue(g.canFire());
        assertTrue("첫 발화 성공", g.markFired());
        assertTrue(g.isAlarming());
        assertTrue(g.isFired());

        // 폴링 루프가 같은 구간에서 계속 평가해도 다시 발화하지 않는다
        assertFalse(g.canFire());
        assertFalse("같은 구간 두 번째 발화 거부", g.markFired());

        // 알람 끄기 → 알람 표시만 꺼지고 같은 구간에서 재발화 금지
        g.dismiss();
        assertFalse(g.isAlarming());
        assertTrue(g.isFired());
        assertFalse("알람 끄기 후 같은 구간 재발화 금지", g.markFired());

        // 다음 구간 시작 → 새 구간에 대해 다시 1회 발화 가능
        g.nextLeg();
        assertEquals(1, g.legIndex());
        assertFalse(g.isFired());
        assertTrue(g.canFire());
        assertTrue("다음 구간 첫 발화 성공", g.markFired());
        assertFalse("다음 구간 두 번째 발화 거부", g.markFired());

        // 새 경로 시작
        g.reset();
        assertEquals(0, g.legIndex());
        assertTrue(g.canFire());
    }

    // ---------- 3. 1개 역 구간 출발 게이트 ----------

    @Test
    public void oneStopLeg_waitsAtOriginThenFiresAfterDeparture() {
        List<StopPoint> s = stops(2); // 여의도(0) → 신길(1)
        int alight = 1;
        int threshold = 1;
        assertEquals("1역 전 기준 = 출발역", 0, AlarmLogic.triggerStopIndex(alight, threshold));
        assertTrue(AlarmLogic.triggerIsAtOrigin(alight, threshold));

        // 출발역에 정차 중(GPS index 0, 도착역까지 1km, 막 시작) → 발화하지 않음
        AlarmLogic.Progress atOrigin = AlarmLogic.routeProgress(s, latAtKm(0.0), 127.0);
        assertFalse(AlarmLogic.originDepartureGate(atOrigin.index, 1000.0, 400.0, 5_000L));
        // GPS 지터로 살짝 투영돼도(0.1역) 아직 출발 전
        assertFalse(AlarmLogic.originDepartureGate(0.1, 900.0, 400.0, 5_000L));

        // 실제로 출발해 다음 역 방향으로 진행(0.35역) → 발화
        AlarmLogic.Progress departed = AlarmLogic.routeProgress(s, latAtKm(0.35), 127.0);
        assertTrue(AlarmLogic.originDepartureGate(departed.index, 650.0, 400.0, 20_000L));

        // 실시간 열차 위치가 '출발'(idx 0.5)을 주면 → 발화
        assertTrue(AlarmLogic.originDepartureGate(0.5, 500.0, 400.0, 5_000L));

        // 출발역에 서 있지만 GPS가 없어(curIdx<0) 도착역 반경 안 → 확실히 이동함 → 발화
        assertTrue(AlarmLogic.originDepartureGate(-1.0, 150.0, 400.0, 5_000L));
        // 정보가 없고 도착역도 멀면 → 대기
        assertFalse(AlarmLogic.originDepartureGate(-1.0, 1000.0, 400.0, 5_000L));
        // 정보가 전혀 없어도 안전 시간(120초)이 지나면 발화
        assertFalse(AlarmLogic.originDepartureGate(-1.0, -1.0, 400.0, 119_999L));
        assertTrue(AlarmLogic.originDepartureGate(-1.0, -1.0, 400.0, 120_000L));
    }

    @Test
    public void oneStopLeg_gateIsAdditive_existingProgressRuleUnchanged() {
        List<StopPoint> s = stops(2);
        // 기존 규칙(shouldTriggerByProgress)은 그대로: 출발역 index 0에서도 true (기존 유닛테스트 보존)
        AlarmLogic.Progress atOrigin = AlarmLogic.routeProgress(s, latAtKm(0.0), 127.0);
        assertTrue(AlarmLogic.shouldTriggerByProgress(atOrigin, 1, 1));
        // 서비스는 여기에 originDepartureGate를 추가로 곱해 출발 전 발화를 막는다
        assertFalse(AlarmLogic.originDepartureGate(atOrigin.index, 1000.0, 400.0, 1_000L));
    }

    @Test
    public void originGate_onlyAppliesWhenTriggerStopIsOrigin() {
        // 여의도 → 신길(1역): threshold 1 → 출발역 기준
        assertTrue(AlarmLogic.triggerIsAtOrigin(1, 1));
        // 2역 구간에서 1역 전 → 기준은 index 1 (출발역 아님)
        assertFalse(AlarmLogic.triggerIsAtOrigin(2, 1));
        // 2역 구간에서 2역 전 → index 0 (출발역)
        assertTrue(AlarmLogic.triggerIsAtOrigin(2, 2));
        // 3역 구간 1역 전 → index 2
        assertFalse(AlarmLogic.triggerIsAtOrigin(3, 1));
        // 도착역이 출발역과 같은 비정상 구간(alight 0)은 출발 게이트 대상 아님
        assertFalse(AlarmLogic.triggerIsAtOrigin(0, 1));
    }

    @Test
    public void normalSegments_stillTriggerBeforeOrigin() {
        List<StopPoint> s = stops(20); // 신길 → 병점 (19개 역) 형태
        int alight = 19;
        AlarmLogic.Progress p = AlarmLogic.routeProgress(s, latAtKm(0.0), 127.0);
        assertFalse(AlarmLogic.triggerIsAtOrigin(alight, 1));
        assertFalse("출발역에서는 아직 1역 전 알림 아님", AlarmLogic.shouldTriggerByProgress(p, alight, 1));
        AlarmLogic.Progress near = AlarmLogic.routeProgress(s, latAtKm(18.2), 127.0);
        assertTrue("도착 1역 전에서 발화", AlarmLogic.shouldTriggerByProgress(near, alight, 1));
    }

    // ---------- 4. API 키 기본값 ----------

    @Test
    public void apiKey_userStoredKeyWinsOverBuiltIn() {
        assertEquals("user-key", ApiKeyPolicy.resolveKey("  user-key ", "built-in"));
        assertFalse(ApiKeyPolicy.usingBuiltIn("user-key", "built-in"));
    }

    @Test
    public void apiKey_fallsBackToBuiltInWhenUserKeyEmpty() {
        assertEquals("built-in", ApiKeyPolicy.resolveKey("", "built-in"));
        assertEquals("built-in", ApiKeyPolicy.resolveKey("   ", "built-in"));
        assertEquals("built-in", ApiKeyPolicy.resolveKey(null, " built-in "));
        assertTrue(ApiKeyPolicy.usingBuiltIn("", "built-in"));
    }

    @Test
    public void apiKey_emptyWhenNeitherPresent() {
        assertEquals("", ApiKeyPolicy.resolveKey("", ""));
        assertEquals("", ApiKeyPolicy.resolveKey(null, null));
        assertFalse(ApiKeyPolicy.usingBuiltIn("", ""));
    }

    @Test
    public void apiKey_statusLabelNeverExposesKeyValue() {
        String userKey = "SECRET_USER_KEY_VALUE_1234567890";
        String builtIn = "SECRET_BUILTIN_KEY_VALUE_0987654321";
        String labelUser = ApiKeyPolicy.statusLabel(userKey, builtIn);
        String labelBuiltIn = ApiKeyPolicy.statusLabel("", builtIn);
        String labelNone = ApiKeyPolicy.statusLabel("", "");
        assertFalse(labelUser.contains(userKey));
        assertFalse(labelBuiltIn.contains(builtIn));
        assertTrue(labelUser.contains("직접 입력"));
        assertTrue(labelBuiltIn.contains("내장"));
        assertTrue(labelNone.contains("없음"));
    }

    @Test
    public void buildConfig_hasDefaultKeyFields() {
        // 빌드 시 환경변수가 없으면 빈 문자열이 들어간다 — 필드 자체는 항상 존재해야 한다
        assertNotNull(BuildConfig.DEFAULT_SEOUL_SUBWAY_API_KEY);
        assertNotNull(BuildConfig.DEFAULT_PUBLIC_DATA_BUS_API_KEY);
    }
}
