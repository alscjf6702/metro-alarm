package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.mincheol.metrobusalarm.core.FavoriteOrder;
import com.mincheol.metrobusalarm.core.RouteReverser;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.RoutePlan;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.json.JSONArray;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * v2.5: ⇄ 역방향 + 즐겨찾기 순서(▲/▼) 테스트.
 *  - 단일 지하철 구간(신길→병점: 1호선 지선 분기) 역방향 재계산
 *  - 다중 환승 경로(여의도→병점: 5호선→1호선) 역방향: 구간 순서·환승역 연결·정류장 반전
 *  - 버스(GPS/수동) 구간 반전, 노선 기반 routeId 구간은 GPS 기준 전환 + 안내
 *  - 혼합(버스+지하철) 경로 반전
 *  - 불가능한 버스 구간은 친절한 메시지 + 원본 유지
 *  - 즐겨찾기 순서 swap/경계 보호/JSON 저장 호환
 */
public class ReverseRouteTest {

    private static SubwayRepository repo;

    @BeforeClass
    public static void load() throws Exception {
        InputStream is = ReverseRouteTest.class.getResourceAsStream("/subway_data.json");
        assertNotNull("test resource subway_data.json missing", is);
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        repo = new SubwayRepository(sb.toString());
    }

    private static List<String> names(List<StopPoint> stops) {
        List<String> out = new ArrayList<>();
        for (StopPoint s : stops) out.add(s.name);
        return out;
    }

    private static RouteLeg busLeg(String from, String to, double flat, double flng, double tlat, double tlng, String... mids) {
        RouteLeg leg = new RouteLeg();
        leg.type = RouteLeg.TYPE_BUS;
        leg.routeName = "1000";
        leg.routeSource = "MANUAL";
        leg.lineColor = "#43A047";
        leg.fromName = from;
        leg.fromLat = flat;
        leg.fromLng = flng;
        leg.toName = to;
        leg.toLat = tlat;
        leg.toLng = tlng;
        leg.stops.add(new StopPoint(from, flat, flng, "B1"));
        double lat = flat, lng = flng;
        int k = 0;
        for (String m : mids) {
            lat += 0.001;
            lng += 0.001;
            leg.stops.add(new StopPoint(m, lat, lng, "M" + (++k)));
        }
        leg.stops.add(new StopPoint(to, tlat, tlng, "B2"));
        leg.dir = "GPS 반경 200m";
        return leg;
    }

    // ---------- 지하철 ----------

    @Test
    public void singleSubwayLeg_reversesFromToStopsAndDir_viaSubwayData() {
        List<RouteLeg> legs = repo.findRoute("신길", "병점");
        assertNotNull("신길 → 병점 경로", legs);
        assertEquals("1호선 단일 구간", 1, legs.size());
        RouteLeg orig = legs.get(0);
        List<String> origNames = names(orig.stops);
        assertTrue("구간 역 수 2 이상", origNames.size() > 5);
        assertEquals("신길", origNames.get(0));
        assertEquals("병점", origNames.get(origNames.size() - 1));

        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertTrue("역방향 성공: " + r.message, r.ok);
        assertEquals(1, r.legs.size());
        RouteLeg rev = r.legs.get(0);
        assertEquals("병점", rev.fromName);
        assertEquals("신길", rev.toName);
        assertEquals("병점", rev.stops.get(0).name);
        assertEquals("신길", rev.stops.get(rev.stops.size() - 1).name);
        assertEquals("정류장 수 동일", origNames.size(), rev.stops.size());
        // SubwayData 그래프에서 다시 계산한 역 순서가 원본의 정확한 역순이어야 한다
        List<String> expect = new ArrayList<>(origNames);
        java.util.Collections.reverse(expect);
        assertEquals(expect, names(rev.stops));
        assertEquals("방면 표시는 새 도착역 기준", "신길 방면", rev.dir);
        assertEquals("1호선", rev.lineName);
        assertEquals("1", rev.lineId);
        assertEquals(1001, rev.subwayId);
        assertTrue("메시지에 방향 안내", r.message.contains("병점 → 신길"));
        // 좌표도 SubwayData에서 다시 계산됨
        SubwayRepository.StationInfo byeongjeom = repo.getStation("병점");
        assertEquals(byeongjeom.lat, rev.stops.get(0).lat, 1e-9);
        assertEquals(byeongjeom.lng, rev.stops.get(0).lng, 1e-9);
        // 급행 정차역 표시도 유지
        boolean anyExpress = false;
        for (StopPoint sp : rev.stops) if (sp.express) anyExpress = true;
        boolean origAnyExpress = false;
        for (StopPoint sp : orig.stops) if (sp.express) origAnyExpress = true;
        assertEquals("급행 표시 유지", origAnyExpress, anyExpress);
    }

    @Test
    public void reverseTwice_returnsOriginalRoute() {
        List<RouteLeg> legs = repo.findRoute("신길", "병점");
        RouteReverser.Result once = RouteReverser.reverse(legs, repo);
        assertTrue(once.ok);
        RouteReverser.Result twice = RouteReverser.reverse(once.legs, repo);
        assertTrue(twice.ok);
        RouteLeg back = twice.legs.get(0);
        assertEquals("신길", back.fromName);
        assertEquals("병점", back.toName);
        assertEquals(names(legs.get(0).stops), names(back.stops));
        assertEquals("병점 방면", back.dir);
    }

    @Test
    public void multiTransferSubway_reversesOrderAndKeepsTransferChain() {
        List<RouteLeg> legs = repo.findRoute("여의도", "병점");
        assertNotNull("여의도 → 병점 경로", legs);
        assertTrue("환승 2구간 이상", legs.size() >= 2);
        int n = legs.size();

        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertTrue("역방향 성공: " + r.message, r.ok);
        assertEquals(n, r.legs.size());
        // 구간 순서 반전 + 각 구간 출발↔도착 반전
        for (int i = 0; i < n; i++) {
            RouteLeg o = legs.get(n - 1 - i);
            RouteLeg v = r.legs.get(i);
            assertEquals(o.lineId, v.lineId);
            assertEquals(o.lineName, v.lineName);
            assertEquals(o.toName, v.fromName);
            assertEquals(o.fromName, v.toName);
            List<String> revNames = names(v.stops);
            List<String> origNames = names(o.stops);
            java.util.Collections.reverse(origNames);
            assertEquals(o.lineLabel() + " 정류장 역순", origNames, revNames);
            assertEquals(o.fromName + " 방면", v.dir);
        }
        // 환승역 연결: 앞 구간 도착역 == 다음 구간 출발역
        for (int i = 0; i < n - 1; i++) {
            assertEquals("환승역 연결", r.legs.get(i).toName, r.legs.get(i + 1).fromName);
        }
        assertEquals("여의도", r.legs.get(n - 1).toName);
        assertEquals("병점", r.legs.get(0).fromName);
        assertTrue("메시지에 역방향 방향", r.message.contains("병점 → 여의도"));
    }

    // ---------- 버스 ----------

    @Test
    public void gpsBusLeg_reversesStopsAndKeepsGpsMode() {
        RouteLeg bus = busLeg("병점역후문", "병점역", 37.2068, 127.0320, 37.2069, 127.0340, "병점사거리");
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(bus);

        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertTrue(r.message, r.ok);
        assertFalse("GPS 전용 버스는 실시간 폴백 안내 없음", r.busGpsFallback);
        RouteLeg rev = r.legs.get(0);
        assertEquals("병점역", rev.fromName);
        assertEquals("병점역후문", rev.toName);
        assertEquals(37.2069, rev.fromLat, 1e-9);
        assertEquals(127.0340, rev.fromLng, 1e-9);
        assertEquals(37.2068, rev.toLat, 1e-9);
        assertEquals(Arrays.asList("병점역", "병점사거리", "병점역후문"), names(rev.stops));
        assertTrue("GPS 방향 유지", rev.dir.contains("GPS"));
        assertEquals(RouteLeg.TYPE_BUS, rev.type);
        assertEquals("1000", rev.routeName);
    }

    @Test
    public void routeBoundBusLeg_clearsDirectionalRouteId_andNotifiesGpsFallback() {
        RouteLeg bus = busLeg("병점역후문", "병점역", 37.2068, 127.0320, 37.2069, 127.0340, "병점사거리", "병점중");
        bus.routeSource = "GBIS";
        bus.routeId = "233000031";
        bus.boardOrder = 5;
        bus.staOrder = 8;
        bus.toId = "200000079";
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(bus);

        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertTrue(r.message, r.ok);
        assertTrue("방향별 routeId 버스는 GPS 기준 전환 안내", r.busGpsFallback);
        RouteLeg rev = r.legs.get(0);
        assertEquals("방향별 routeId는 비운다(반대 방향 실시간 조회 방지)", "", rev.routeId);
        assertEquals("순번 초기화", 0, rev.boardOrder);
        assertEquals(0, rev.staOrder);
        assertEquals("REVERSED", rev.routeSource);
        assertTrue("방면 + GPS 안내", rev.dir.contains("병점역후문 방면") && rev.dir.contains("GPS"));
        assertEquals(Arrays.asList("병점역", "병점중", "병점사거리", "병점역후문"), names(rev.stops));
        assertTrue("메시지에 버스 GPS 안내 포함", r.message.contains("버스") && r.message.contains("GPS"));
    }

    // ---------- 혼합 경로 ----------

    @Test
    public void mixedBusAndSubway_reversesWholePlan() {
        List<RouteLeg> subway = repo.findRoute("병점", "서울");
        assertNotNull("병점 → 서울 경로", subway);
        assertTrue(subway.size() >= 1);
        RouteLeg bus = busLeg("병점역후문", "병점역", 37.2068, 127.0320, 37.2069, 127.0340);
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(bus);
        legs.addAll(subway);
        int n = legs.size();

        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertTrue(r.message, r.ok);
        assertEquals(n, r.legs.size());
        assertEquals("버스 구간이 맨 뒤로", RouteLeg.TYPE_BUS, r.legs.get(n - 1).type);
        assertEquals("병점역", r.legs.get(n - 1).fromName);
        assertEquals("병점역후문", r.legs.get(n - 1).toName);
        assertEquals("지하철이 맨 앞으로", RouteLeg.TYPE_SUBWAY, r.legs.get(0).type);
        assertEquals("서울", r.legs.get(0).fromName);
        assertEquals("병점", r.legs.get(0).toName);
        for (int i = 0; i < n - 1; i++) {
            // 버스 정류장명("병점역")과 지하철 역명("병점")처럼 표기 차이는 "역"을 떼고 연결을 확인
            String a = r.legs.get(i).toName.replace("역", "");
            String b = r.legs.get(i + 1).fromName.replace("역", "");
            assertEquals("구간 연결", a, b);
        }
    }

    // ---------- 불가능한 경우 ----------

    @Test
    public void impossibleBusLeg_failsWithFriendlyMessage_andOriginalIsUntouched() {
        RouteLeg broken = new RouteLeg();
        broken.type = RouteLeg.TYPE_BUS;
        broken.routeName = "1000";
        broken.fromName = "병점역후문";
        broken.toName = "병점역";
        broken.stops.add(new StopPoint("병점역후문", 37.2068, 127.0320, "B1")); // 정류장 1곳뿐
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(broken);

        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertFalse("불가능한 버스는 실패", r.ok);
        assertTrue("버스 안내 문구: " + r.message, r.message.contains("버스") && r.message.contains("역방향"));
        // 원본 목록/구간은 그대로
        assertEquals("병점역후문", legs.get(0).fromName);
        assertEquals("병점역", legs.get(0).toName);
        assertEquals(1, legs.get(0).stops.size());
    }

    @Test
    public void busLegWithoutCoordinates_failsFriendly() {
        RouteLeg zero = busLeg("A정류장", "B정류장", 0.0, 0.0, 0.0, 0.0);
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(zero);
        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertFalse(r.ok);
        assertTrue(r.message, r.message.contains("좌표"));
    }

    @Test
    public void sameFromToBus_failsFriendly() {
        RouteLeg same = new RouteLeg();
        same.type = RouteLeg.TYPE_BUS;
        same.routeName = "1000";
        same.fromName = "병점역";
        same.toName = "병점역";
        same.fromLat = 37.2;
        same.fromLng = 127.0;
        same.toLat = 37.2;
        same.toLng = 127.0;
        same.stops.add(new StopPoint("병점역", 37.2, 127.0, "1"));
        same.stops.add(new StopPoint("병점역", 37.2, 127.0, "2"));
        List<RouteLeg> legs = new ArrayList<>();
        legs.add(same);
        RouteReverser.Result r = RouteReverser.reverse(legs, repo);
        assertFalse(r.ok);
        assertTrue(r.message, r.message.contains("버스") && r.message.contains("역방향"));
    }

    @Test
    public void emptyLegs_failsFriendly() {
        RouteReverser.Result r = RouteReverser.reverse(new ArrayList<RouteLeg>(), repo);
        assertFalse(r.ok);
        assertTrue(r.message, r.message.contains("경로"));
        RouteReverser.Result r2 = RouteReverser.reverse(null, repo);
        assertFalse(r2.ok);
    }

    // ---------- 즐겨찾기 순서 (▲/▼) ----------

    private static RoutePlan fav(String name, long id) {
        RouteLeg l = new RouteLeg();
        l.type = RouteLeg.TYPE_SUBWAY;
        l.lineId = "1";
        l.lineName = "1호선";
        l.fromName = "병점";
        l.toName = "서울";
        l.stops.add(new StopPoint("병점", 37.207, 127.033, "1"));
        l.stops.add(new StopPoint("서울", 37.5547, 126.9726, "2"));
        RoutePlan p = new RoutePlan(name, new ArrayList<>(Arrays.asList(l)));
        p.id = id;
        return p;
    }

    @Test
    public void favoriteOrder_swapMovesItem_andBoundariesAreProtected() {
        List<RoutePlan> favs = new ArrayList<>(Arrays.asList(fav("퇴근", 1L), fav("출근", 2L), fav("주말", 3L)));
        assertFalse("맨 위 ▲ 불가", FavoriteOrder.canMoveUp(0));
        assertTrue("두 번째 ▲ 가능", FavoriteOrder.canMoveUp(1));
        assertTrue("두 번째 ▼ 가능", FavoriteOrder.canMoveDown(1, 3));
        assertFalse("맨 아래 ▼ 불가", FavoriteOrder.canMoveDown(2, 3));

        assertFalse("맨 위에서 ▲ 시도 실패", FavoriteOrder.swap(favs, 0, -1));
        assertFalse("맨 아래에서 ▼ 시도 실패", FavoriteOrder.swap(favs, 2, 1));
        assertEquals("경계 실패 시 순서 유지", Arrays.asList("퇴근", "출근", "주말"),
                Arrays.asList(favs.get(0).name, favs.get(1).name, favs.get(2).name));

        assertTrue("아래로 이동", FavoriteOrder.swap(favs, 0, 1));
        assertEquals("출근→위, 퇴근→아래", Arrays.asList("출근", "퇴근", "주말"),
                Arrays.asList(favs.get(0).name, favs.get(1).name, favs.get(2).name));
        assertEquals("ID도 함께 이동", 2L, favs.get(0).id);

        assertTrue("위로 이동", FavoriteOrder.swap(favs, 2, -1));
        assertEquals(Arrays.asList("출근", "주말", "퇴근"),
                Arrays.asList(favs.get(0).name, favs.get(1).name, favs.get(2).name));

        assertFalse("delta 0 불가", FavoriteOrder.swap(favs, 1, 0));
        assertFalse("범위 밖 인덱스", FavoriteOrder.swap(favs, 5, 1));
        assertFalse("null 목록", FavoriteOrder.swap(null, 0, 1));
    }

    @Test
    public void favoriteOrder_survivesJsonPersistence_likeSharedPreferencesStore() {
        // RouteStore.saveFavorites/loadFavorites 와 같은 JSON 배열 직렬화 왕복
        List<RoutePlan> favs = new ArrayList<>(Arrays.asList(fav("퇴근", 11L), fav("출근", 22L)));
        // ▼ 로 순서를 바꾼 뒤 저장
        assertTrue(FavoriteOrder.swap(favs, 0, 1));
        JSONArray arr = new JSONArray();
        for (RoutePlan p : favs) arr.put(p.toJson());

        // 다시 불러온 것처럼 파싱 (기존 id/이름/구간 데이터 100% 호환)
        List<RoutePlan> loaded = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            loaded.add(RoutePlan.fromJson(arr.optJSONObject(i)));
        }
        assertEquals("저장된 순서 유지", Arrays.asList("출근", "퇴근"),
                Arrays.asList(loaded.get(0).name, loaded.get(1).name));
        assertEquals("기존 id 유지", 22L, loaded.get(0).id);
        assertEquals("기존 id 유지", 11L, loaded.get(1).id);
        assertEquals("구간 데이터 유지", "1호선", loaded.get(0).legs.get(0).lineName);
        assertEquals("서울", loaded.get(0).legs.get(0).toName);

        // 불러온 뒤에도 한 번 더 이동 가능 (퇴근을 위로 → 다시 [퇴근, 출근])
        assertTrue(FavoriteOrder.swap(loaded, 1, -1));
        assertEquals("퇴근", loaded.get(0).name);
        assertEquals("출근", loaded.get(1).name);
    }

    @Test
    public void routeStore_moveFavorite_persistsViaSharedPreferences() throws Exception {
        String store = readFile("src/main/java/com/mincheol/metrobusalarm/data/RouteStore.java");
        assertTrue("moveFavorite 구현", store.contains("public static boolean moveFavorite(Context c, long id, int delta)"));
        assertTrue("순수 swap 로직 사용", store.contains("FavoriteOrder.swap(favs, idx, delta)"));
        assertTrue("SharedPreferences 에 즉시 저장", store.contains("saveFavorites(c, favs)"));
        assertTrue("기존 즐겨찾기 로드는 그대로(호환)", store.contains("loadFavorites(c)") && !store.contains("favorite_order_v"));
        String main = readFile("src/main/java/com/mincheol/metrobusalarm/MainActivity.java");
        assertTrue("▲/▼ 버튼 생성", main.contains("makeFavoriteMoveButton(\"▲\"") && main.contains("makeFavoriteMoveButton(\"▼\""));
        assertTrue("경계 비활성", main.contains("FavoriteOrder.canMoveUp(favIndex)") && main.contains("FavoriteOrder.canMoveDown(favIndex, favCount)"));
        assertTrue("클릭 시 저장 호출", main.contains("RouteStore.moveFavorite(MainActivity.this, fav.id, delta)"));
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
}
