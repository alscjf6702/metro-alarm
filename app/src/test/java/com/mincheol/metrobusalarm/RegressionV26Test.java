package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;

/**
 * v2.6 회귀 테스트 — 따뜻한 파스텔 UI 리뉴얼.
 *  1) 라이트 테마(크림 배경 · 흰 카드 · 코랄 포인트)와 라이트 상태바/내비게이션바 아이콘
 *  2) 둥글둥글한 모서리(카드 22dp · 칩/탭 999dp · 다이얼로그 24dp · 버튼 20dp)
 *  3) 지하철 노선도(MetroMapView) 파스텔 팔레트 · 흰색 halo 라벨 · 코랄 내 열차 뱃지
 *  4) 버스 지도(bus_map.html) 밝은 파스텔 타일(CartoDB light → OSM 폴백) · 물방울 핀 · 크림 오프라인 배경
 *  5) 다크 테마 색(#0A0F1E 등) 잔존 0건, 기존 기능/ID 유지
 *  6) 버전 2.6 / 26
 */
public class RegressionV26Test {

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

    private static String color(String colorsXml, String name) {
        String needle = "<color name=\"" + name + "\">";
        int i = colorsXml.indexOf(needle);
        assertTrue("색 리소스 누락: " + name, i >= 0);
        int start = i + needle.length();
        int end = colorsXml.indexOf("</color>", start);
        return colorsXml.substring(start, end).trim();
    }

    // ---------- 1. 라이트 테마 ----------

    @Test
    public void theme_isWarmCreamLight_withLightSystemBars() throws Exception {
        String themes = readFile("src/main/res/values/themes.xml");
        assertTrue("라이트 Material 테마", themes.contains("parent=\"Theme.MaterialComponents.Light.NoActionBar\""));
        assertTrue("windowLightStatusBar true", themes.contains("<item name=\"android:windowLightStatusBar\">true</item>"));
        assertTrue("windowLightNavigationBar true", themes.contains("<item name=\"android:windowLightNavigationBar\">true</item>"));
        assertFalse("다크 테마 아님", themes.contains("Theme.MaterialComponents.NoActionBar"));
        assertTrue("배경 @color/bg", themes.contains("<item name=\"android:colorBackground\">@color/bg</item>"));
        assertTrue("상태바/내비바 @color/bg", themes.contains("<item name=\"android:statusBarColor\">@color/bg</item>")
                && themes.contains("<item name=\"android:navigationBarColor\">@color/bg</item>"));
        assertTrue("버튼 둥글게 20dp", themes.contains("<item name=\"cornerRadius\">20dp</item>"));
        assertTrue("다이얼로그 24dp 모양", themes.contains("ShapeAppearance.Metro.Dialog") && themes.contains("<item name=\"cornerSize\">24dp</item>"));
    }

    @Test
    public void edgeToEdge_usesDarkSystemBarIcons_onLightBackground() throws Exception {
        String edge = readFile("src/main/java/com/mincheol/metrobusalarm/EdgeToEdge.java");
        assertTrue("라이트 상태바 아이콘", edge.contains("setAppearanceLightStatusBars(true)"));
        assertTrue("라이트 내비게이션 아이콘", edge.contains("setAppearanceLightNavigationBars(true)"));
        assertFalse("다크 배경용 false 금지", edge.contains("setAppearanceLightStatusBars(false)")
                || edge.contains("setAppearanceLightNavigationBars(false)"));
        assertTrue("setTag 키는 앱 리소스 ID", edge.contains("R.id.tag_edge_base_padding"));
        assertFalse("generateViewId 사용 금지(주석 제외 필수)", stripComments(edge).contains("generateViewId"));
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

    // ---------- 2. 팔레트 · 둥근 모서리 ----------

    @Test
    public void colors_pastelPalette() throws Exception {
        String c = readFile("src/main/res/values/colors.xml");
        assertEquals("따뜻한 크림 배경", "#FFF9F2", color(c, "bg"));
        assertEquals("순백 카드", "#FFFFFF", color(c, "card"));
        assertEquals("연한 따뜻한 테두리", "#F1E5D8", color(c, "stroke"));
        assertEquals("코코아 차콜 본문", "#3B312B", color(c, "text_primary"));
        assertEquals("보조 텍스트", "#7E6E64", color(c, "text_secondary"));
        assertEquals("코랄 피치 포인트", "#FF7F66", color(c, "accent"));
        assertEquals("레몬 크림 배너", "#FFF4D6", color(c, "lemon"));
        assertEquals("허니 브라운 글씨", "#8A6116", color(c, "warn"));
        assertEquals("소프트 민트", "#34B38A", color(c, "mint"));
        assertEquals("소프트 로즈", "#E8687A", color(c, "rose"));
        assertEquals("스카이 블루", "#5B8DEF", color(c, "sky"));
        assertEquals("선택 탭 코랄 파스텔", "#FFE8DE", color(c, "tab_on"));
        assertEquals("지도 크림 베이지", "#FFF7EE", color(c, "map_bg"));
        assertEquals("지도 비활성 노선", "#E5DCD2", color(c, "map_inactive_line"));
        // 대비 4.5:1 이상: 흰 글자 버튼 배경(accent_dark) / 연한 배경 위 진한 글씨
        assertEquals("#C44C35", color(c, "accent_dark"));
        assertEquals("#2A63C7", color(c, "accent2"));
        assertEquals("#17795A", color(c, "ok"));
        assertEquals("#C43D52", color(c, "danger"));
    }

    @Test
    public void drawables_areRoundedAndLight() throws Exception {
        assertTrue("카드 22dp·연한 테두리", readFile("src/main/res/drawable/bg_card.xml").contains("android:radius=\"22dp\"")
                && readFile("src/main/res/drawable/bg_card.xml").contains("@color/stroke"));
        assertTrue("선택 탭 999dp pill", readFile("src/main/res/drawable/bg_tab_on.xml").contains("android:radius=\"999dp\""));
        assertTrue("비선택 탭 999dp pill", readFile("src/main/res/drawable/bg_tab_off.xml").contains("android:radius=\"999dp\""));
        assertTrue("칩 999dp pill", readFile("src/main/res/drawable/bg_chip.xml").contains("android:radius=\"999dp\""));
        assertTrue("입력창 16dp", readFile("src/main/res/drawable/bg_input.xml").contains("android:radius=\"16dp\""));
        assertTrue("행 16dp", readFile("src/main/res/drawable/bg_row.xml").contains("android:radius=\"16dp\""));
        assertTrue("다이얼로그 24dp", readFile("src/main/res/drawable/bg_dialog.xml").contains("android:radius=\"24dp\""));
        String banner = readFile("src/main/res/drawable/bg_banner.xml");
        assertTrue("레몬 크림 배너", banner.contains("#FFF4D6") && banner.contains("android:radius=\"22dp\""));
    }

    @Test
    public void layouts_noDarkHexColors_andRoundTabs() throws Exception {
        String main = readFile("src/main/res/layout/activity_main.xml");
        String wide = readFile("src/main/res/layout-sw600dp/activity_main.xml");
        String banner = readFile("src/main/res/layout/view_active_banner.xml");
        String dialog = readFile("src/main/res/layout/dialog_station_info.xml");
        assertTrue("탭 44dp", main.contains("android:layout_height=\"44dp\""));
        assertTrue("펼침 탭 44dp", wide.contains("android:layout_height=\"44dp\""));
        assertTrue("배너 글씨 코코아", banner.contains("@color/text_primary") && !banner.contains("#D7E3FF"));
        assertTrue("배너 배지 민트/로즈", banner.contains("@color/ok") && banner.contains("@color/danger"));
        assertTrue("역 다이얼로그 순백·24dp 둥근 시트", dialog.contains("android:background=\"@drawable/bg_dialog\""));
        // 레이아웃 어디에도 다크 테마 하드코딩 색이 남아 있지 않다
        for (String rel : new String[]{"activity_main.xml", "activity_bus_map.xml", "activity_settings.xml",
                "dialog_station_info.xml", "view_active_banner.xml", "view_bus_tab.xml", "view_plan_tab.xml",
                "view_subway_tab.xml", "view_train_tab.xml"}) {
            String x = readFile("src/main/res/layout/" + rel);
            for (String dark : new String[]{"#0A0F1E", "#070B16", "#0E1526", "#1A2440", "#6B7A99", "#D7E3FF"}) {
                assertFalse(rel + " 에 다크 색 잔존: " + dark, x.contains(dark));
            }
        }
    }

    // ---------- 3. 지하철 노선도 ----------

    @Test
    public void metroMap_isPastelCream_withHaloLabels_andCoralTrain() throws Exception {
        String m = readFile("src/main/java/com/mincheol/metrobusalarm/MetroMapView.java");
        assertTrue("크림 베이지 배경 상수", m.contains("MAP_BG = 0xFFFFF7EE"));
        assertTrue("비활성 노선 상수", m.contains("MAP_INACTIVE_LINE = 0xFFE5DCD2"));
        assertTrue("코코아 라벨", m.contains("MAP_LABEL_TEXT = 0xFF3B312B"));
        assertTrue("흰색 halo", m.contains("MAP_LABEL_HALO = 0xFFFFFFFF") && m.contains("pTextHalo"));
        assertTrue("코랄 내 열차", m.contains("MAP_CORAL = 0xFFFF7F66"));
        assertTrue("둥근 선", m.contains("Paint.Cap.ROUND") && m.contains("Paint.Join.ROUND"));
        assertTrue("파스텔 변환 헬퍼", m.contains("static int pastelize("));
        assertTrue("뱃지 라벨", m.contains("drawStopBadge"));
        assertFalse("다크 배경 제거", m.contains("0xFF070B16"));
        assertFalse("다크 라벨 제거", m.contains("0xFFEAF1FF") || m.contains("0xFFDCE6FF"));
    }

    // ---------- 4. 버스 지도 ----------

    @Test
    public void busMap_isBrightPastelTiles_withTeardropPins() throws Exception {
        String h = readFile("src/main/assets/bus_map.html");
        assertTrue("OSM 타일", h.contains("tile.openstreetmap.org/{z}/{x}/{y}.png"));
        assertFalse("API 키 필요한 CartoDB 타일 미사용", h.contains("cartocdn"));
        assertTrue("따뜻한 파스텔 필터", h.contains("saturate(0.55) brightness(1.05) contrast(0.92) sepia(0.10)"));
        assertTrue("타일 도착 시 즉시 다시 그리기", h.contains("schedule(); // 타일이 도착하면"));
        assertTrue("크림 아이보리 바탕", h.contains("#FFF9F2") && h.contains("#FFF7EE"));
        assertTrue("오프라인 연한 베이지 길선", h.contains("drawOfflineBackground") && h.contains("#F1E0CC"));
        assertTrue("물방울 핀", h.contains("function drawPin") && h.contains("bezierCurveTo"));
        assertTrue("선택 핀 코랄", h.contains("PIN_SELECTED = '#FF7F66'"));
        assertTrue("파스텔 핀 색", h.contains("GBIS: '#5B8DEF'") && h.contains("SEOUL: '#34B38A'"));
        assertTrue("흰색 둥근 칩 라벨", h.contains("rgba(255,255,255,0.94)") && h.contains("#FFE8DE"));
        assertTrue("코코아 글씨", h.contains("INK = '#3B312B'"));
        assertFalse("다크 배경 제거", h.contains("#070B16") || h.contains("#0E1730"));
        // 기존 브리지 API 유지
        for (String api : new String[]{"window.setStops", "window.setMyLocation", "window.goMyLocation",
                "window.fitToStops", "window.zoomIn", "window.zoomOut", "window.clearSelection"}) {
            assertTrue("브리지 API 유지: " + api, h.contains(api));
        }
        String act = readFile("src/main/java/com/mincheol/metrobusalarm/BusMapActivity.java");
        assertTrue("WebView 배경 크림색", act.contains("#FFF9F2"));
    }

    @Test
    public void dialogAndBanner_useSoftPastelChips_andReadableText() throws Exception {
        String dlg = readFile("src/main/java/com/mincheol/metrobusalarm/StationInfoDialog.java");
        assertTrue("라인 배지 파스텔", dlg.contains("blend(c, 0xFFFFFFFF, 0.90f)"));
        assertTrue("방향 칩 파스텔", dlg.contains("R.color.surface_blue") && dlg.contains("R.color.mint_bg"));
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("도착 배지 파스텔", main.contains("stylePastelLineBadge"));
        assertTrue("기본 버튼 흰 글자 대비 확보(accent_dark)", main.contains("makeSmallButton(\"▶ 알림 시작\", color(R.color.accent_dark), Color.WHITE, 0)"));
        assertFalse("다크 시절 하드코딩 텍스트색 제거", main.contains("0xFFF2F6FF") || main.contains("0xFF9AA8C7"));
        String settings = readFile("src/main/java/com/mincheol/metrobusalarm/SettingsActivity.java");
        assertFalse("설정 화면 하드코딩 색 제거", settings.contains("0xFF9AA8C7") || settings.contains("0xFF42D392") || settings.contains("0xFFFF5A6E"));
    }

    // ---------- 5. 기존 기능/자산 유지 ----------

    @Test
    public void v25Features_arePreserved() throws Exception {
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("⇄ 역방향 유지", main.contains("reverseDraftRoute()") && main.contains("RouteReverser.reverse"));
        assertTrue("즐겨찾기 ▲/▼ 유지", main.contains("makeFavoriteMoveButton(\"▲\"") && main.contains("makeFavoriteMoveButton(\"▼\""));
        assertTrue("역 정보 다이얼로그 유지", main.contains("showStationInfoDialog(info)"));
        assertTrue("전체 화면 지도 유지", main.contains("setFullscreenMap"));
        String train = readFile("src/main/res/layout/view_train_tab.xml");
        assertTrue("지도 최소 420dp 유지", train.contains("android:minHeight=\"420dp\"") || train.contains("android:layout_height=\"420dp\""));
        assertTrue("⛶ 전체 화면 버튼 유지", train.contains("⛶ 전체 화면"));
    }

    @Test
    public void version_is26_code26() {
        assertEquals("2.6", BuildConfig.VERSION_NAME);
        assertEquals(26, BuildConfig.VERSION_CODE);
    }
}
