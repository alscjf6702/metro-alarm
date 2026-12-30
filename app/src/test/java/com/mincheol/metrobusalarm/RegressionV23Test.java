package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.EtaCalculator;
import com.mincheol.metrobusalarm.core.MapFocusWindow;
import com.mincheol.metrobusalarm.core.PositionResolver;
import com.mincheol.metrobusalarm.core.RouteAutoMatcher;
import com.mincheol.metrobusalarm.core.StatusFormatter;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;
import com.mincheol.metrobusalarm.net.BusApi;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * v2.3 버그 회귀 테스트.
 *  1) 상단 배너 중복 문구 제거 (상태 / ⏱ ETA / 📍 위치 반영 각 1번씩, 모니터 알림도 1번씩)
 *  2) 실시간 열차 위치(군포) vs GPS 자동 매칭(명학) 불일치 → 하나의 기준 역으로 통일 + ETA·남은 역수 일치
 *  3) 노선도 초기 포커스 범위(약 5~8개 역) 계산
 *  4) 레이아웃 회귀: 지도 최소 420dp · 전체 화면 버튼/바 · 2줄 요약 카드 · 컴팩트 배너
 *  5) 버스 정류장 지도 찾기: 버스 탭 버튼 · BusMapActivity 매니페스트 · OSM 타일 + 오프라인 폴백 캔버스 HTML
 */
public class RegressionV23Test {

    private static SubwayRepository repo;

    @BeforeClass
    public static void load() throws Exception {
        InputStream is = RegressionV23Test.class.getResourceAsStream("/subway_data.json");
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

    // ---------- 1. 중복 문구 제거 ----------

    @Test
    public void bannerStatus_stripsDedicatedEtaAndMatchLines_andDedupes() {
        // v2.2 스크린샷처럼 상태 안에 ETA/위치 반영 줄이 두 번씩 들어온 경우
        String oldStatus = "1호선 신길 → 병점\n"
                + "현재: 군포 부근 · 다음 알림: 세류역 (1역 전)\n"
                + "현재 위치 반영: 1호선 명학역 → 병점역 (남은 9역)\n"
                + "⏱ 환승 완료 · 도착역까지 약 18분 (9정거장)\n"
                + "실시간 열차 0680 · 군포 도착\n"
                + "⏱ 환승 완료 · 도착역까지 약 18분 (9정거장)\n"
                + "📍 현재 위치 반영: 1호선 명학역 → 병점역 (남은 9역)";
        String body = StatusFormatter.bannerStatus(oldStatus);
        assertFalse("ETA 줄은 배너 전용 줄로만 그려야 한다", body.contains("⏱"));
        assertFalse("위치 반영 줄은 배너 전용 줄로만 그려야 한다", body.contains("📍"));
        assertEquals("기본 상태 줄은 중복 없이 남는다", 1, countOccurrences(body, "현재: 군포 부근"));
        assertEquals(1, countOccurrences(body, "실시간 열차 0680 · 군포 도착"));

        String etaLine = StatusFormatter.etaLine("환승 완료", "도착역까지 약 18분 (9정거장)");
        String matchLine = StatusFormatter.matchLine("현재 위치 반영: 1호선 군포역 → 병점역 (남은 6역)");
        String banner = body + "\n" + etaLine + "\n" + matchLine;
        assertEquals("환승 완료 · 도착역까지 문구는 1번", 1, countOccurrences(banner, "환승 완료 · 도착역까지 약 18분 (9정거장)"));
        assertEquals("현재 위치 반영 문구는 1번", 1, countOccurrences(banner, "현재 위치 반영: 1호선 군포역 → 병점역 (남은 6역)"));
    }

    @Test
    public void notificationText_hasEachLineExactlyOnce() {
        String status = "1호선 신길 → 병점\n현재: 군포 부근 · 다음 알림: 세류역 (1역 전)\n실시간 열차 0680 · 군포 도착";
        String match = "현재 위치 반영: 1호선 군포역 → 병점역 (남은 6역)";
        String text = StatusFormatter.notificationText(status, match, "환승 완료", "도착역까지 약 12분 (6정거장)");
        assertEquals(1, countOccurrences(text, "환승 완료 · 도착역까지 약 12분 (6정거장)"));
        assertEquals(1, countOccurrences(text, match));
        assertEquals(1, countOccurrences(text, "실시간 열차 0680 · 군포 도착"));
        // 같은 내용이 상태에 또 들어 있어도 알림 본문에는 1번만
        String dupStatus = status + "\n⏱ 환승 완료 · 도착역까지 약 12분 (6정거장)\n" + match;
        String text2 = StatusFormatter.notificationText(dupStatus, match, "환승 완료", "도착역까지 약 12분 (6정거장)");
        assertEquals(1, countOccurrences(text2, "도착역까지 약 12분 (6정거장)"));
        assertEquals(1, countOccurrences(text2, "현재 위치 반영: 1호선 군포역"));
    }

    @Test
    public void joinEta_dropsDuplicateAndHandlesEmpty() {
        assertEquals("환승 완료", StatusFormatter.joinEta("환승 완료", ""));
        assertEquals("도착역까지 약 12분 (6정거장)", StatusFormatter.joinEta("", "도착역까지 약 12분 (6정거장)"));
        assertEquals("같은 문구", StatusFormatter.joinEta("같은 문구", "같은 문구"));
        assertEquals("환승 완료 · 도착역까지 약 12분 (6정거장)",
                StatusFormatter.joinEta("환승 완료", "도착역까지 약 12분 (6정거장)"));
        assertEquals("", StatusFormatter.etaLine("", ""));
        assertEquals("", StatusFormatter.matchLine(null));
    }

    @Test
    public void compactSummary_matchesBriefExampleShape() {
        String pos = "현재 위치: 1호선 군포역 도착 중";
        assertEquals("군포역 도착 중", StatusFormatter.shortPosition(pos));
        assertEquals("군포역 도착 중 · 도착역까지 약 12분 (6정거장)",
                StatusFormatter.compactSummary(pos, "환승 완료", "도착역까지 약 12분 (6정거장)"));
        // 도착 ETA가 없으면 환승 ETA 사용
        assertEquals("군포역 도착 중 · 환승역까지 약 8분 (4정거장)",
                StatusFormatter.compactSummary(pos, "환승역까지 약 8분 (4정거장)", ""));
        // 버스 문구
        assertEquals("병점역후문 → 병점역 방향 이동 중 (GPS)",
                StatusFormatter.shortPosition("현재 위치: 1000번 버스 병점역후문 → 병점역 방향 이동 중 (GPS)"));
        // 2줄 카드 둘째 줄
        assertEquals("⏱ 환승 완료 · 도착역까지 약 12분 (6정거장)",
                StatusFormatter.trainDetail("환승 완료", "도착역까지 약 12분 (6정거장)", "현재 위치 반영: …"));
        assertEquals("📍 현재 위치 반영: 1호선 군포역 → 병점역 (남은 6역)",
                StatusFormatter.trainDetail("", "", "현재 위치 반영: 1호선 군포역 → 병점역 (남은 6역)"));
    }

    // ---------- 2. 실시간 위치 vs GPS 매칭 기준 역 통일 ----------

    private static RouteLeg syntheticLeg(int stops) {
        RouteLeg l = new RouteLeg();
        l.type = RouteLeg.TYPE_SUBWAY;
        l.lineName = "1호선";
        l.fromName = "신길";
        l.toName = "병점";
        for (int i = 0; i < stops; i++) {
            String name = i == 0 ? "신길" : (i == stops - 1 ? "병점" : "역" + i);
            l.stops.add(new StopPoint(name, 37.5 + i * 0.01, 127.0, ""));
        }
        return l;
    }

    @Test
    public void resolver_liveFurtherThanGps_usesLiveStation() {
        // GPS 자동 매칭 명학(index 4) vs 실시간 열차 군포(index 6) → 더 진행된 군포 기준
        PositionResolver.Basis b = PositionResolver.resolve(true, 4, true, 6, 11);
        assertTrue(b.valid);
        assertEquals(6, b.stopIndex);
        assertTrue("실시간 위치를 기준으로 삼아야 한다", b.fromLive);
    }

    @Test
    public void resolver_gpsFurtherThanLive_usesGpsStation() {
        PositionResolver.Basis b = PositionResolver.resolve(true, 7, true, 5, 11);
        assertTrue(b.valid);
        assertEquals(7, b.stopIndex);
        assertFalse(b.fromLive);
    }

    @Test
    public void resolver_equalOrSingleSource() {
        PositionResolver.Basis tie = PositionResolver.resolve(true, 5, true, 5, 11);
        assertTrue(tie.valid);
        assertEquals(5, tie.stopIndex);
        assertTrue("같은 역이면 실시간(도착/출발 상태) 우선", tie.fromLive);

        PositionResolver.Basis gpsOnly = PositionResolver.resolve(true, 3, false, 6, 11);
        assertTrue(gpsOnly.valid);
        assertEquals(3, gpsOnly.stopIndex);
        assertFalse(gpsOnly.fromLive);

        PositionResolver.Basis liveOnly = PositionResolver.resolve(false, 3, true, 8, 11);
        assertTrue(liveOnly.valid);
        assertEquals(8, liveOnly.stopIndex);
        assertTrue(liveOnly.fromLive);

        assertFalse(PositionResolver.resolve(false, -1, false, -1, 11).valid);
        assertFalse(PositionResolver.resolve(true, 3, true, 4, 0).valid);
        // 범위 밖 인덱스는 경계로 보정
        assertEquals(10, PositionResolver.resolve(true, 3, true, 99, 11).stopIndex);
        assertEquals(10, PositionResolver.resolve(true, 99, false, -1, 11).stopIndex);
        assertFalse("음수 인덱스는 매칭 없음으로 간주", PositionResolver.resolve(true, -5, false, -1, 11).valid);
    }

    @Test
    public void realRoute_gunpoVsMyeonghak_matchTextAndEtaAgree() {
        List<RouteLeg> legs = repo.findRoute("명학", "병점");
        assertNotNull("명학 → 병점 경로가 있어야 한다", legs);
        assertEquals(1, legs.size());
        RouteLeg leg = legs.get(0);
        int myeonghak = -1, gunpo = -1;
        for (int i = 0; i < leg.stops.size(); i++) {
            if ("명학".equals(leg.stops.get(i).name)) myeonghak = i;
            if ("군포".equals(leg.stops.get(i).name)) gunpo = i;
        }
        assertTrue("명학역 인덱스", myeonghak >= 0);
        assertTrue("군포역 인덱스", gunpo > myeonghak);

        PositionResolver.Basis b = PositionResolver.resolve(true, myeonghak, true, gunpo, leg.stops.size());
        assertEquals(gunpo, b.stopIndex);
        assertTrue(b.fromLive);

        EtaCalculator.Eta eta = EtaCalculator.calculate(legs, 0, b.stopIndex, false);
        String matchText = RouteAutoMatcher.reflectBanner(leg, b.stopIndex);
        int last = leg.stops.size() - 1;
        int expectedRemain = last - gunpo;
        assertEquals(expectedRemain, eta.destStops);
        assertEquals("도착역까지 약 " + eta.destMinutes + "분 (" + expectedRemain + "정거장)",
                EtaCalculator.destText(eta, leg));
        assertTrue("현재 위치 반영 문구가 군포역 기준이어야 한다: " + matchText,
                matchText.equals("현재 위치 반영: 1호선 군포역 → 병점역 (남은 " + expectedRemain + "역)"));
        // 명학 기준(남은 9역)보다 줄어들어야 한다
        int remainFromMyeonghak = last - myeonghak;
        assertTrue(eta.destStops < remainFromMyeonghak);
    }

    // ---------- 3. 노선도 포커스 범위(5~8개 역) ----------

    @Test
    public void focusWindow_coversCurrentStationWithFiveToEightStations() {
        for (int count = 0; count < 40; count++) {
            int[] r = MapFocusWindow.range(14, count);
            if (count == 0) {
                assertEquals(0, r[0]);
                assertEquals(-1, r[1]);
                continue;
            }
            int n = r[1] - r[0] + 1;
            int c = Math.min(14, count - 1);
            assertTrue("역 수는 5~8 범위 (count=" + count + ", n=" + n + ")",
                    n >= Math.min(count, MapFocusWindow.MIN_STATIONS) && n <= MapFocusWindow.MAX_STATIONS);
            assertTrue("현재 역 포함 (count=" + count + ")", r[0] <= c && c <= r[1]);
        }
        int[] mid = MapFocusWindow.range(14, 30);
        assertEquals(8, mid[1] - mid[0] + 1);
        assertTrue(mid[0] <= 14 && mid[1] >= 14);
        int[] start = MapFocusWindow.range(0, 30);
        assertEquals(0, start[0]);
        assertEquals(7, start[1]);
        int[] end = MapFocusWindow.range(29, 30);
        assertEquals(29, end[1]);
        assertEquals(22, end[0]);
        assertEquals(4, MapFocusWindow.count(0, 4));
        // 주변 역이 많은데도 8개 이하
        assertEquals(8, MapFocusWindow.count(20, 100));
    }

    // ---------- 4. 레이아웃 회귀 ----------

    @Test
    public void trainLayout_mapHasMinHeight420_andFullscreenAndTwoLineSummary() throws Exception {
        String train = readFile("src/main/res/layout/view_train_tab.xml");
        assertTrue("MetroMapView 최소 높이 420dp", train.contains("android:id=\"@+id/metroMap\""));
        assertTrue("지도 minHeight 420dp", train.contains("android:minHeight=\"420dp\""));
        assertTrue("지도 컨테이너 기본 높이 420dp", train.contains("android:layout_height=\"420dp\""));
        assertTrue("지도 컨테이너 id", train.contains("android:id=\"@+id/mapContainer\""));
        assertTrue("전체 화면 버튼", train.contains("android:id=\"@+id/trainFullscreenBtn\"") && train.contains("전체 화면"));
        assertTrue("전체 화면 상단 반투명 바", train.contains("android:id=\"@+id/fullscreenBar\"") && train.contains("android:id=\"@+id/fullscreenBarText\""));
        assertTrue("전체 화면 닫기", train.contains("android:id=\"@+id/fullscreenCloseBtn\""));
        assertTrue("2줄 요약 카드(위치)", train.contains("android:id=\"@+id/trainPosText\""));
        assertTrue("2줄 요약 카드(남은 시간)", train.contains("android:id=\"@+id/trainSummaryDetail\""));
        assertFalse("v2.2 카드의 4개 개별 줄은 제거", train.contains("trainEtaDest") || train.contains("trainEtaTransfer") || train.contains("trainMatchText"));
        assertTrue("전체화면을 위해 카드/칩/컨트롤을 숨길 id", train.contains("android:id=\"@+id/trainSummaryCard\"")
                && train.contains("android:id=\"@+id/trainChipsScroll\"") && train.contains("android:id=\"@+id/trainControlRow\""));
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("프로그램으로도 지도 높이 최소 420dp 보장", main.contains("Math.max(dp(420), viewport - chrome - mapTop)"));
        assertTrue("전체 화면 시 지도가 뷰포트 전체를 차지", main.contains("targetH = Math.max(dp(420), viewport - chrome - mapTop)") || main.contains("viewport - chrome - mapTop"));
    }

    @Test
    public void bannerLayout_hasFullAndCompactVariants() throws Exception {
        String banner = readFile("src/main/res/layout/view_active_banner.xml");
        assertTrue(banner.contains("android:id=\"@+id/bannerFull\""));
        assertTrue(banner.contains("android:id=\"@+id/bannerCompact\""));
        assertTrue(banner.contains("android:id=\"@+id/bannerCompactText\""));
        assertTrue(banner.contains("android:id=\"@+id/bannerCompactDismiss\""));
        assertTrue(banner.contains("android:id=\"@+id/bannerCompactStop\""));
        // 두 레이아웃 모두 같은 include 를 사용한다
        String portrait = readFile("src/main/res/layout/activity_main.xml");
        String wide = readFile("src/main/res/layout-sw600dp/activity_main.xml");
        assertTrue(portrait.contains("@layout/view_active_banner") && portrait.contains("@layout/view_train_tab"));
        assertTrue(wide.contains("@layout/view_active_banner") && wide.contains("@layout/view_train_tab"));
        assertTrue(portrait.contains("android:id=\"@+id/headerBar\"") && portrait.contains("android:id=\"@+id/tabBar\""));
        assertTrue(wide.contains("android:id=\"@+id/headerBar\"") && wide.contains("android:id=\"@+id/tabBar\"") && wide.contains("android:id=\"@+id/planPaneWrapper\""));
    }

    @Test
    public void mapView_hasLabelCollisionAndPillAndFocusWindow() throws Exception {
        String map = readFile("src/main/java/com/mincheol/metrobusalarm/MetroMapView.java");
        assertTrue("둥근 어두운 배경 필(roundRect)", map.contains("drawRoundRect") && map.contains("pChip"));
        assertTrue("라벨 겹침 방지", map.contains("overlapsPlaced") && map.contains("trainExclude"));
        assertTrue("내 열차 주변 줌 계산", map.contains("focusOnLegWindow") && map.contains("MapFocusWindow.range"));
        assertTrue("자동 포커스", map.contains("autoFollow") && map.contains("performAutoFocus"));
    }

    // ---------- 5. 버스 정류장 지도 찾기 (v2.3 추가) ----------

    @Test
    public void busTab_hasMapFindButton_andManifestRegistersMapActivity() throws Exception {
        String bus = readFile("src/main/res/layout/view_bus_tab.xml");
        assertTrue("🗺️ 지도에서 찾기 버튼", bus.contains("android:id=\"@+id/busMapBtn\"") && bus.contains("지도에서 찾기"));
        String manifest = readFile("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains(".BusMapActivity"));
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue(main.contains("openBusMap") && main.contains("REQ_BUS_MAP") && main.contains("onActivityResult"));
        // 서울 버스 위치 기반 주변 정류장 API
        assertNotNull(BusApi.class.getMethod("getSeoulAround", String.class, double.class, double.class, int.class));
        assertNotNull(BusApi.class.getMethod("getGbisAround", String.class, double.class, double.class));
    }

    @Test
    public void busMapHtml_usesOsmTiles_offlineFallbackCanvas_andBridge() throws Exception {
        String html = readFile("src/main/assets/bus_map.html");
        assertTrue("OpenStreetMap 타일 직접 로드", html.contains("https://tile.openstreetmap.org/{z}/{x}/{y}.png"));
        assertTrue("외부 CDN 라이브러리 없음", !html.contains("unpkg.com") && !html.contains("cdnjs") && !html.contains("leaflet.js"));
        assertTrue("폴백 캔버스", html.contains("<canvas") && html.contains("tileFail") && html.contains("오프라인"));
        assertTrue("핀 탭 → Android 브리지", html.contains("Android.onStopTap") && html.contains("window.setStops") && html.contains("window.goMyLocation"));
        assertTrue("확대/축소", html.contains("zoomIn") && html.contains("zoomOut") && html.contains("＋") && html.contains("−"));
        assertTrue("내 위치로 이동", html.contains("meBtn") && html.contains("goMyLocation"));
        assertTrue("지도 이동 시 주변 정류장 요청", html.contains("Android.onViewport"));
        assertTrue("검색 결과에 맞춰 보기", html.contains("window.fitToStops"));

        String activity = readFile("src/main/java/com/mincheol/metrobusalarm/BusMapActivity.java");
        assertTrue("출발/도착으로 선택 버튼", activity.contains("ROLE_BOARD") && activity.contains("ROLE_ALIGHT")
                && activity.contains("EXTRA_ROLE"));
        assertTrue("EdgeToEdge 인셋 적용", activity.contains("EdgeToEdge.setUp(this)") && activity.contains("EdgeToEdge.applySystemBarPadding"));
        assertTrue("WebView JS 브리지", activity.contains("addJavascriptInterface") && activity.contains("@JavascriptInterface"));
        assertTrue("주변 정류장 경기 GBIS + 서울", activity.contains("BusApi.getGbisAround") && activity.contains("BusApi.getSeoulAround"));
        assertTrue("내장·직접 등록·검색 결과 사용", activity.contains("BusStopSeed.load") && activity.contains("RouteStore.loadCustomStops") && activity.contains("BusApi.searchGbisStations"));
    }

    @Test
    public void version_is26_code26() {
        // v2.3 버그 회귀 테스트는 유지하고, 버전은 v2.6으로 올라간다(RegressionV24Test에서도 확인).
        assertEquals("2.6", BuildConfig.VERSION_NAME);
        assertEquals(26, BuildConfig.VERSION_CODE);
    }
}
