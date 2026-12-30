package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.EtaCalculator;
import com.mincheol.metrobusalarm.core.StatusFormatter;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * v2.4 회귀 테스트.
 *  A) v2.3 실행 즉시 크래시 수정: EdgeToEdge가 View.generateViewId()를 setTag 키로 쓰지 않고 앱 리소스 ID를 쓰는지
 *  B) 실시간 기준 도착 예정 시각: 안전한 시각 계산(자정 넘김·0분·비정상 값 방어), 문구 조합(중복 방지),
 *     실제 경로(명학→병점, 여의도→병점)에서 ETA 문구 + 도착 예정 시각, 배너/카드/알림에서 시각 1회만 표시
 */
public class RegressionV24Test {

    private static SubwayRepository repo;
    private static final TimeZone KST = TimeZone.getTimeZone("Asia/Seoul");

    @BeforeClass
    public static void load() throws Exception {
        InputStream is = RegressionV24Test.class.getResourceAsStream("/subway_data.json");
        assertNotNull("test resource subway_data.json missing", is);
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        repo = new SubwayRepository(sb.toString());
    }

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

    private static int countOccurrences(String text, String needle) {
        if (text == null || needle == null || needle.isEmpty()) return 0;
        int count = 0, idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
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

    /** 2026-12-30 19:38:00 (KST) 의 epoch millis. */
    private static long kst(int hour, int minute) {
        Calendar c = Calendar.getInstance(KST);
        c.clear();
        c.set(2026, Calendar.DECEMBER, 30, hour, minute, 0);
        return c.getTimeInMillis();
    }

    // ---------- A. v2.3 실행 크래시 회귀 ----------

    @Test
    public void edgeToEdge_neverUsesGenerateViewIdAsTagKey() throws Exception {
        String raw = readFile("src/main/java/com/mincheol/metrobusalarm/EdgeToEdge.java");
        String ids = readFile("src/main/res/values/ids.xml");
        // 주석을 뺀 "실제 코드"에서만 generateViewId를 금지한다 (설명 주석에는 크래시 이력이 적혀 있음)
        StringBuilder code = new StringBuilder();
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")) continue;
            code.append(line).append('\n');
        }
        String edge = code.toString();
        assertFalse("View.generateViewId()는 setTag(int,Object) 키로 쓸 수 없다(IllegalArgumentException)",
                edge.contains("generateViewId"));
        assertTrue("setTag 키는 앱 리소스 ID(@id/tag_edge_base_padding)여야 한다",
                edge.contains("R.id.tag_edge_base_padding"));
        assertTrue(ids.contains("name=\"tag_edge_base_padding\""));
        assertTrue("ids.xml은 id 타입 리소스로 선언", ids.contains("type=\"id\""));
    }

    @Test
    public void mainActivity_bindsAllNewV23Views_withoutMissingIds() throws Exception {
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        // v2.3에서 새로 추가된 바인딩 (한쪽 레이아웃 누락 시 setOnClickListener에서 NPE가 나던 지점)
        String[] bound = {
                "headerBar", "headerTitle", "headerSubtitle", "tabBar", "mainRoot",
                "bannerFull", "bannerCompact", "bannerCompactBadge", "bannerCompactText",
                "bannerCompactDismiss", "bannerCompactStop",
                "trainSummaryCard", "trainChipsScroll", "trainControlRow", "mapContainer",
                "fullscreenBar", "fullscreenBarText", "fullscreenCloseBtn", "trainSummaryDetail",
                "busMapBtn"
        };
        for (String id : bound) {
            assertTrue("MainActivity에 R.id." + id + " 바인딩이 있어야 한다", main.contains("R.id." + id));
        }
    }

    // ---------- B. 실시간 기준 도착 예정 시각 ----------

    @Test
    public void arrivalClock_formats24hClock_andGuardsEdgeCases() {
        long now = kst(19, 38);
        assertEquals("19:56", EtaCalculator.arrivalClock(now, 18, KST)); // 예: 도착역까지 약 18분
        assertEquals("19:42", EtaCalculator.arrivalClock(now, 4, KST));  // 예: 환승역까지 약 4분
        assertEquals("20:08", EtaCalculator.arrivalClock(kst(19, 23), 45, KST));
        assertEquals("자정을 넘기면 날짜가 바뀐 00:10", "00:10", EtaCalculator.arrivalClock(kst(23, 50), 20, KST));
        assertEquals("정오 표기 12:05", "12:05", EtaCalculator.arrivalClock(kst(11, 50), 15, KST));
        assertEquals("0분이면 시각 없음", "", EtaCalculator.arrivalClock(now, 0, KST));
        assertEquals("음수 분은 시각 없음", "", EtaCalculator.arrivalClock(now, -5, KST));
        assertEquals("잘못된 기준 시각은 시각 없음", "", EtaCalculator.arrivalClock(0L, 10, KST));
        // 기본 시간대 버전도 같은 형식(HH:mm)이고, KST 결과와 형식이 일치
        String def = EtaCalculator.arrivalClock(now, 18);
        assertTrue("HH:mm 형식이어야 한다: " + def, def.matches("\\d{2}:\\d{2}"));
    }

    @Test
    public void withArrival_appendsOnce_andNeverDuplicates() {
        long now = kst(19, 38);
        String base = "도착역까지 약 18분 (9정거장)";
        String expected = base + " · " + EtaCalculator.arrivalClock(now, 18) + " 도착 예정";
        assertEquals(expected, EtaCalculator.withArrival(base, now, 18));
        // 이미 시각이 들어 있으면 다시 붙이지 않는다
        assertEquals(expected, EtaCalculator.withArrival(expected, now, 18));
        assertEquals(1, countOccurrences(EtaCalculator.withArrival(expected, now, 18), "도착 예정"));
        // 방어: 빈 값·null·0분·음수
        assertEquals("", EtaCalculator.withArrival("", now, 18));
        assertEquals("", EtaCalculator.withArrival(null, now, 18));
        assertEquals("환승 완료", EtaCalculator.withArrival("환승 완료", now, 0));
        assertEquals(base, EtaCalculator.withArrival(base, 0L, 18));
    }

    @Test
    public void destTextAt_realGunpoToByeongjeom_includesArrivalClock() {
        List<RouteLeg> legs = repo.findRoute("군포", "병점");
        assertNotNull("군포 → 병점 경로", legs);
        RouteLeg leg = legs.get(0);
        int idx = -1;
        for (int i = 0; i < leg.stops.size(); i++) {
            if ("군포".equals(leg.stops.get(i).name)) idx = i;
        }
        assertTrue("군포역 인덱스", idx >= 0);
        EtaCalculator.Eta eta = EtaCalculator.calculate(legs, 0, idx, false);
        long anchor = kst(19, 38);
        String text = EtaCalculator.destTextAt(eta, leg, anchor);
        String base = EtaCalculator.destText(eta, leg);
        assertTrue("기본 문구 유지: " + text, text.startsWith(base));
        String clock = EtaCalculator.arrivalClock(anchor, eta.destMinutes);
        assertEquals(base + " · " + clock + " 도착 예정", text);
        assertEquals("도착 예정 시각은 정확히 1번", 1, countOccurrences(text, "도착 예정"));
        // 단일 구간이라 환승 ETA는 없다
        assertEquals("", EtaCalculator.transferTextAt(eta, leg, anchor));
        // 기준 시각(anchor)이 같으면 몇 번을 불러도 예정 시각이 밀리지 않는다
        assertEquals(text, EtaCalculator.destTextAt(eta, leg, anchor));
    }

    @Test
    public void transferAndDestTextAt_twoLegRoute_matchBriefExamples() {
        List<RouteLeg> legs = repo.findRoute("여의도", "병점");
        assertNotNull("여의도 → 병점 경로", legs);
        assertTrue("환승이 있는 2구간 이상", legs.size() >= 2);
        // 1구간(5호선 여의도 → 신길): 환승역까지 남은 시간 + 도착 예정 시각
        RouteLeg first = legs.get(0);
        EtaCalculator.Eta e0 = EtaCalculator.calculate(legs, 0, 0, false);
        long anchor = kst(19, 38);
        String tr = EtaCalculator.transferTextAt(e0, first, anchor);
        assertTrue("환승역까지 약 N분 … · HH:mm 도착 예정 형식: " + tr,
                tr.matches("환승역까지 약 \\d+분 \\(\\d+정거장\\) · \\d{2}:\\d{2} 도착 예정"));
        String dest = EtaCalculator.destTextAt(e0, first, anchor);
        assertTrue("도착역까지 약 N분 … · HH:mm 도착 예정 형식: " + dest,
                dest.matches("도착역까지 약 \\d+분 \\(\\d+정거장\\) · \\d{2}:\\d{2} 도착 예정"));
        assertEquals("도착 예정 시각 1번", 1, countOccurrences(dest, "도착 예정"));

        // 2구간(1호선 신길 → 병점): 이미 환승을 지났으므로 "환승 완료"(시각 없음) + 도착 시각
        RouteLeg second = legs.get(1);
        EtaCalculator.Eta e1 = EtaCalculator.calculate(legs, 1, 0, false);
        assertEquals("환승 완료", EtaCalculator.transferTextAt(e1, second, anchor));

        // 도착역에 다 왔으면 시각을 붙이지 않는다
        EtaCalculator.Eta arrived = EtaCalculator.calculate(legs, 0, first.stops.size() - 1, false);
        assertEquals("환승역 도착 · 곧 갈아타세요", EtaCalculator.transferTextAt(arrived, first, anchor));
    }

    @Test
    public void arrivalClock_atActualStop_agreesWithRemainingMinutes() {
        List<RouteLeg> legs = repo.findRoute("명학", "병점");
        assertNotNull(legs);
        RouteLeg leg = legs.get(0);
        int gunpo = -1;
        for (int i = 0; i < leg.stops.size(); i++) {
            if ("군포".equals(leg.stops.get(i).name)) gunpo = i;
        }
        EtaCalculator.Eta eta = EtaCalculator.calculate(legs, 0, gunpo, false);
        long anchor = kst(19, 38);
        String dest = EtaCalculator.destTextAt(eta, leg, anchor);
        // 예: "도착역까지 약 12분 (6정거장) · 19:50 도착 예정" — 남은 분과 시각이 같은 기준(12분)에서 나온다
        String expectedClock = EtaCalculator.arrivalClock(anchor, eta.destMinutes);
        assertTrue(dest.contains("도착역까지 약 " + eta.destMinutes + "분 (" + eta.destStops + "정거장)"));
        assertTrue(dest.endsWith(" · " + expectedClock + " 도착 예정"));
    }

    @Test
    public void statusFormatter_bannerCardNotification_showArrivalClockOnce() {
        List<RouteLeg> legs = repo.findRoute("여의도", "병점");
        RouteLeg first = legs.get(0);
        EtaCalculator.Eta eta = EtaCalculator.calculate(legs, 0, 0, false);
        long anchor = kst(19, 38);
        String tr = EtaCalculator.transferTextAt(eta, first, anchor);
        String dest = EtaCalculator.destTextAt(eta, first, anchor);
        String clockDest = EtaCalculator.arrivalClock(anchor, eta.destMinutes);
        String match = "현재 위치 반영: 5호선 여의도역 → 신길역 (남은 1역)";

        // 배너 ETA 줄
        String etaLine = StatusFormatter.etaLine(tr, dest);
        assertTrue(etaLine.startsWith("⏱ "));
        assertEquals("도착 예정 시각이 배너에 2번 나오면 안 된다", 2,
                countOccurrences(etaLine, "도착 예정")); // 환승 + 도착 각 1번
        assertEquals(1, countOccurrences(etaLine, clockDest + " 도착 예정"));

        // 내 열차 카드 둘째 줄
        String card = StatusFormatter.trainDetail(tr, dest, match);
        assertTrue(card.startsWith("⏱ "));
        assertEquals(1, countOccurrences(card, clockDest + " 도착 예정"));

        // 컴팩트 배너 / 전체 화면 바 (도착 ETA 우선)
        String compact = StatusFormatter.compactSummary("현재 위치: 5호선 여의도역 도착 중", tr, dest);
        assertEquals("여의도역 도착 중 · " + dest, compact);
        assertEquals(1, countOccurrences(compact, clockDest + " 도착 예정"));

        // 모니터 알림 본문 — 시각이 붙은 문구를 다시 넣어도 1번씩만
        String notif = StatusFormatter.notificationText("5호선 여의도 → 신길\n현재: 다음 알림: 신길역 (1역 전)", match, tr, dest);
        assertEquals(1, countOccurrences(notif, clockDest + " 도착 예정"));
        assertEquals(1, countOccurrences(notif, match));

        // StatusFormatter 위임 헬퍼도 중복을 막는다
        assertEquals(dest, StatusFormatter.withArrival(dest, anchor, eta.destMinutes));
        assertTrue(StatusFormatter.withArrival("도착역까지 약 18분 (9정거장)", anchor, 18).endsWith(" 도착 예정"));
    }

    @Test
    public void service_usesAnchoredArrivalClock() throws Exception {
        String svc = readFile("src/main/java/com/mincheol/metrobusalarm/AlarmForegroundService.java");
        assertTrue(svc.contains("EtaCalculator.transferTextAt(eta, leg, etaAnchorMs)"));
        assertTrue(svc.contains("EtaCalculator.destTextAt(eta, leg, etaAnchorMs)"));
        // 기준 역이 바뀔 때만 anchor를 현재 시각으로 갱신 (정차 중 예정 시각이 1분씩 밀리지 않게)
        assertTrue(svc.contains("etaAnchorStop != etaStopIdx"));
        assertTrue(svc.contains("etaAnchorMs = now;"));
        // 새 경로 시작·다음 구간·종료 때 anchor 초기화 (필드 선언 제외 3곳)
        int resets = 0;
        for (String line : stripComments(svc).split("\n")) {
            String t = line.trim();
            if (t.startsWith("private ")) continue;
            if (t.equals("etaAnchorMs = 0L;")) resets++;
        }
        assertEquals("anchor 초기화는 시작·다음구간·종료 3곳", 3, resets);
    }

    @Test
    public void version_is25_code25() {
        assertEquals("2.5", BuildConfig.VERSION_NAME);
        assertEquals(25, BuildConfig.VERSION_CODE);
    }
}
