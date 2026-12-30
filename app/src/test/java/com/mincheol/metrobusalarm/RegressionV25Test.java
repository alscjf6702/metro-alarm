package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;

/**
 * v2.5 회귀 테스트 (레이아웃·연결·기능 배치).
 *  1) 내 경로 상단 잘림 수정: 상단 패딩 + 탭 진입/재그리기 시 맨 위로 스크롤
 *  2) ⇄ 역방향 버튼(두 레이아웃 공통 include) + MainActivity 연결
 *  3) 즐겨찾기 ▲/▼ 버튼 + SharedPreferences 저장
 *  4) 설정 화면 버전 문구 BuildConfig.VERSION_NAME 동적 표시 (v2.1 하드코딩 제거)
 *  5) 역 탭 다이얼로그: 실시간 도착 + 공식 시간표 (평일/토/휴일, 상행/하행), 백그라운드 스레드 + 종료 체크
 *  6) 정류장 온라인 검색 병렬화(경기 먼저 반영, 서울 실패/타임아웃 안내)
 *  7) BusMapActivity 핀 탭 도착 정보(경기 GBIS/서울) + 기존 출발/도착 버튼 유지
 */
public class RegressionV25Test {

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

    @Test
    public void planTab_topClippingFix_scrollsToTopAndHasPadding() throws Exception {
        String plan = readFile("src/main/res/layout/view_plan_tab.xml");
        assertTrue("내 경로 목록 상단 패딩", plan.contains("android:paddingTop=\"6dp\""));
        assertTrue("하단 패딩 유지", plan.contains("android:paddingBottom=\"28dp\""));
        assertTrue("clipToPadding 유지", plan.contains("android:clipToPadding=\"false\""));
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("ScrollView 로 스크롤 맨 위로", main.contains("private void scrollPlanToTop()") && main.contains("sv.scrollTo(0, 0)"));
        assertTrue("탭 진입 시 맨 위", main.contains("if (tab == 2) {\n            renderPlan();\n            scrollPlanToTop();"));
        assertTrue("구간 추가/삭제/역방향 후 재그리기에서도 상단 고정", count(main, "scrollPlanToTop();") >= 5);
    }

    @Test
    public void reverseButton_existsAndWiredToRouteReverser() throws Exception {
        String plan = readFile("src/main/res/layout/view_plan_tab.xml");
        assertTrue("⇄ 역방향 버튼", plan.contains("android:id=\"@+id/planReverseBtn\"") && plan.contains("⇄ 역방향"));
        assertTrue("알림 시작 버튼 아래 배치", plan.indexOf("planStartBtn") < plan.indexOf("planReverseBtn"));
        // 두 변형 레이아웃 모두 view_plan_tab 을 include
        String portrait = readFile("src/main/res/layout/activity_main.xml");
        String wide = readFile("src/main/res/layout-sw600dp/activity_main.xml");
        assertTrue(portrait.contains("@layout/view_plan_tab"));
        assertTrue(wide.contains("@layout/view_plan_tab"));
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("버튼 바인딩", main.contains("planReverseBtn = findViewById(R.id.planReverseBtn)"));
        assertTrue("역방향 처리", main.contains("private void reverseDraftRoute()") && main.contains("RouteReverser.reverse(draft.legs, repo)"));
        assertTrue("결과 저장·표시", main.contains("draft.legs = r.legs;") && main.contains("RouteStore.saveDraft(this, draft)"));
        assertTrue("실패 시 친절한 토스트", main.contains("Toast.makeText(this, r.message, Toast.LENGTH_LONG)"));
    }

    @Test
    public void favoritesMoveButtons_andPersistence() throws Exception {
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("▲ 버튼", main.contains("makeFavoriteMoveButton(\"▲\""));
        assertTrue("▼ 버튼", main.contains("makeFavoriteMoveButton(\"▼\""));
        assertTrue("경계 비활성", main.contains("FavoriteOrder.canMoveUp(favIndex)") && main.contains("FavoriteOrder.canMoveDown(favIndex, favCount)"));
        assertTrue("클릭 시 저장", main.contains("RouteStore.moveFavorite(MainActivity.this, fav.id, delta)"));
        String store = readFile("src/main/java/com/mincheol/metrobusalarm/data/RouteStore.java");
        assertTrue("moveFavorite SharedPreferences 영구 저장", store.contains("public static boolean moveFavorite") && store.contains("saveFavorites(c, favs)"));
    }

    @Test
    public void settingsVersion_usesBuildConfigVersionName_notHardcoded() throws Exception {
        String layout = readFile("src/main/res/layout/activity_settings.xml");
        assertTrue("버전 TextView id", layout.contains("android:id=\"@+id/settingsVersionText\""));
        assertFalse("하드코딩 v2.1 제거", layout.contains("타고내림 알림 v2.1"));
        String act = readFile("src/main/java/com/mincheol/metrobusalarm/SettingsActivity.java");
        assertTrue("BuildConfig.VERSION_NAME 동적 표시", act.contains("settingsVersionText.setText(\"타고내림 알림 v\" + BuildConfig.VERSION_NAME"));
    }

    @Test
    public void stationTapDialog_arrivalsAndTimetable() throws Exception {
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("역 탭 리스너에서 다이얼로그 호출", main.contains("showStationInfoDialog(info)"));
        assertTrue("다이얼로그 메서드", main.contains("void showStationInfoDialog(SubwayRepository.StationInfo info)"));
        String dlg = readFile("src/main/java/com/mincheol/metrobusalarm/StationInfoDialog.java");
        assertTrue("실시간 도착 정보", dlg.contains("SeoulSubwayApi.getArrivals(key, station)"));
        assertTrue("공식 시간표 2단계", dlg.contains("TimetableApi.findStationCodes") && dlg.contains("TimetableApi.getTimetable"));
        assertTrue("평일/토요일/휴일 칩", dlg.contains("selectWeek(1)") && dlg.contains("selectWeek(2)") && dlg.contains("selectWeek(3)"));
        assertTrue("상행/하행 칩", dlg.contains("selectDir(1)") && dlg.contains("selectDir(2)"));
        assertTrue("백그라운드 스레드", dlg.contains("new Thread(new Runnable()"));
        assertTrue("종료 체크", dlg.contains("host.isFinishing() || host.isDestroyed()"));
        assertTrue("친절한 시간표 오류 안내", dlg.contains("TimetableParser.friendlyError"));

        String layout = readFile("src/main/res/layout/dialog_station_info.xml");
        for (String id : new String[]{"stationDialogTitle", "stationDialogBadges", "stationArrivalStatus", "stationArrivalRows",
                "ttChipWeekday", "ttChipSaturday", "ttChipHoliday", "ttChipUp", "ttChipDown",
                "stationTimetableStatus", "stationTimetableSummary", "stationTimetableRows"}) {
            assertTrue("다이얼로그 레이아웃 id 누락: " + id, layout.contains("android:id=\"@+id/" + id + "\""));
        }
        String api = readFile("src/main/java/com/mincheol/metrobusalarm/net/TimetableApi.java");
        assertTrue("8088 주소", api.contains("http://openapi.seoul.go.kr:8088/"));
        assertTrue("역명 검색 서비스", api.contains("SearchInfoBySubwayNameService"));
        assertTrue("시간표 서비스", api.contains("SearchSTNTimeTableByIDService"));
        String manifest = readFile("src/main/AndroidManifest.xml");
        assertTrue("평문 HTTP 허용", manifest.contains("android:usesCleartextTraffic=\"true\""));
    }

    @Test
    public void stopOnlineSearch_isParallelWithFriendlyStatus() throws Exception {
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        // 경기·서울 스레드 분리 (병렬)
        assertTrue("경기 GBIS 검색", main.contains("BusApi.searchGbisStations(key, q)"));
        assertTrue("서울 버스 검색", main.contains("BusApi.searchSeoulStations(key, q)"));
        assertTrue("병렬 상태 문구", main.contains("BusSearchStatus.build(done[0], counts[0], errs[0]"));
        assertTrue("세대 카운터로 오래된 응답 무시", main.contains("if (seq != stopSearchSeq) return;"));
        String map = readFile("src/main/java/com/mincheol/metrobusalarm/BusMapActivity.java");
        assertTrue("지도 검색도 병렬 상태 문구", map.contains("BusSearchStatus.build(done[0], counts[0], errs[0]"));
        String stat = readFile("src/main/java/com/mincheol/metrobusalarm/core/BusSearchStatus.java");
        assertTrue("경기 먼저 표시", stat.contains("경기 ") && stat.contains("서울 "));
        assertTrue("원인 안내(실패/검색 중)", stat.contains("실패(") && stat.contains("검색 중…"));
        assertTrue("결과 없을 때 안내", stat.contains("온라인 검색 결과 없음"));
    }

    @Test
    public void busMapPinTap_showsArrivals_andKeepsSelectButtons() throws Exception {
        String layout = readFile("src/main/res/layout/activity_bus_map.xml");
        assertTrue("도착정보 상태 TextView", layout.contains("android:id=\"@+id/busCardArrivalsStatus\""));
        assertTrue("도착정보 스크롤 영역", layout.contains("android:id=\"@+id/busCardArrivalsScroll\"") && layout.contains("ScrollView"));
        assertTrue("도착정보 목록", layout.contains("android:id=\"@+id/busCardArrivalsList\""));
        assertTrue("출발/도착 버튼 유지", layout.contains("android:id=\"@+id/busCardBoard\"") && layout.contains("android:id=\"@+id/busCardAlight\""));
        assertTrue("버튼이 도착정보 아래(하단)에 유지", layout.indexOf("busCardArrivalsScroll") < layout.indexOf("busCardBoard"));

        String map = readFile("src/main/java/com/mincheol/metrobusalarm/BusMapActivity.java");
        assertTrue("핀 탭 → 도착정보 조회", map.contains("handleStopTap") && map.contains("loadStopArrivals(selectedStop)"));
        assertTrue("경기 GBIS 도착", map.contains("BusApi.getGbisArrivals(key, stop.stationId)"));
        assertTrue("서울 도착", map.contains("BusApi.getSeoulArrivals(key, stop.mobileNo)"));
        assertTrue("요청 세대 카운터", map.contains("if (seq != arrivalSeq) return;"));
        assertTrue("종료 체크", map.contains("if (isFinishing() || isDestroyed()) return;"));
        assertTrue("최대 높이 제한", map.contains("Math.min(limit, 4)"));
        String busApi = readFile("src/main/java/com/mincheol/metrobusalarm/net/BusApi.java");
        assertTrue("서울 정류소 도착 API", busApi.contains("getStationByUid") && busApi.contains("parseSeoulStopArrivalsXml"));
    }

    @Test
    public void version_is25_code25() {
        assertEquals("2.5", BuildConfig.VERSION_NAME);
        assertEquals(25, BuildConfig.VERSION_CODE);
    }

    private static int count(String s, String needle) {
        int c = 0, i = 0;
        while ((i = s.indexOf(needle, i)) >= 0) {
            c++;
            i += needle.length();
        }
        return c;
    }
}
