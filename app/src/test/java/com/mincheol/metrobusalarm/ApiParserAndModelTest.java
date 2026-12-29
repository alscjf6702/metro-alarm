package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.RoutePlan;
import com.mincheol.metrobusalarm.model.StopPoint;
import com.mincheol.metrobusalarm.net.BusApi;
import com.mincheol.metrobusalarm.net.SeoulSubwayApi;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

public class ApiParserAndModelTest {

    @Test
    public void seoulArrivalParser_readsAllFields() throws Exception {
        String json = "{\"errorMessage\":{\"status\":200,\"code\":\"INFO-000\",\"message\":\"정상 처리되었습니다.\"},"
                + "\"realtimeArrivalList\":[{"
                + "\"subwayId\":\"1001\",\"updnLine\":\"상행\",\"trainLineNm\":\"청량리행 - 세류방면\","
                + "\"statnNm\":\"병점\",\"bstatnNm\":\"청량리\",\"btrainNo\":\"1023\",\"btrainSttus\":\"급행\","
                + "\"arvlMsg2\":\"전역 출발\",\"arvlMsg3\":\"세류\",\"arvlCd\":\"3\",\"barvlDt\":\"120\","
                + "\"recptnDt\":\"2026-12-30 07:30:00\"}]}";
        List<SeoulSubwayApi.Arrival> list = SeoulSubwayApi.parseArrivals(json);
        assertEquals(1, list.size());
        SeoulSubwayApi.Arrival a = list.get(0);
        assertEquals("1001", a.subwayId);
        assertEquals("병점", a.statnNm);
        assertEquals("청량리", a.bstatnNm);
        assertEquals("1023", a.btrainNo);
        assertTrue(a.isExpress());
        assertEquals("급행", a.typeLabel());
        assertEquals("3", a.arvlCd);
    }

    @Test
    public void seoulPositionParser_readsTrains() throws Exception {
        String json = "{\"errorMessage\":{\"status\":200,\"code\":\"INFO-000\",\"message\":\"정상 처리되었습니다.\"},"
                + "\"realtimePositionList\":[{"
                + "\"subwayId\":\"1001\",\"subwayNm\":\"1호선\",\"statnNm\":\"구로\",\"statnTnm\":\"신도림\","
                + "\"trainNo\":\"1023\",\"updnLine\":\"상행\",\"trainSttus\":\"2\",\"recptnDt\":\"2026-12-30 07:31:00\"}]}";
        List<SeoulSubwayApi.TrainPos> list = SeoulSubwayApi.parsePositions(json);
        assertEquals(1, list.size());
        SeoulSubwayApi.TrainPos t = list.get(0);
        assertEquals("구로", t.statnNm);
        assertEquals("신도림", t.statnTnm);
        assertEquals("1023", t.trainNo);
        assertEquals("출발", t.statusLabel());
    }

    @Test
    public void seoulApiError_throws() {
        String json = "{\"errorMessage\":{\"status\":500,\"code\":\"ERROR-300\",\"message\":\"인증키가 유효하지 않습니다.\"}}";
        try {
            SeoulSubwayApi.parseArrivals(json);
            fail("should throw");
        } catch (Exception e) {
            assertTrue(e.getMessage().contains("인증키"));
        }
    }

    @Test
    public void gbisParser_handlesListAndSingleItem() throws Exception {
        String listJson = "{\"response\":{\"comMsgHeader\":\"\",\"msgHeader\":{\"queryTime\":\"2026-12-30 07:30:00\",\"resultCode\":0,\"resultMessage\":\"정상적으로 처리되었습니다.\"},"
                + "\"msgBody\":{\"busArrivalList\":[{\"routeId\":233000031,\"routeName\":\"1000\",\"routeTypeCd\":14,"
                + "\"staOrder\":12,\"predictTime1\":3,\"predictTimeSec1\":180,\"locationNo1\":2,\"stationId\":200000078,"
                + "\"stationNm1\":\"병점역사거리\",\"routeDestName\":\"서울역\",\"flag\":\"RUN\"}]}}}";
        JSONArray items = BusApi.gbisItems(listJson);
        assertEquals(1, items.length());
        JSONObject o = items.getJSONObject(0);
        assertEquals("1000", o.optString("routeName"));
        assertEquals(12, o.optInt("staOrder"));
        assertEquals(2, o.optInt("locationNo1"));

        String singleJson = "{\"response\":{\"msgHeader\":{\"resultCode\":0,\"resultMessage\":\"성공\"},"
                + "\"msgBody\":{\"busArrivalItem\":{\"routeId\":233000031,\"routeName\":\"1000\",\"predictTime1\":5,"
                + "\"locationNo1\":1,\"stationNm1\":\"병점역후문\",\"flag\":\"RUN\",\"staOrder\":13,\"stationId\":200000078}}}}";
        JSONArray single = BusApi.gbisItems(singleJson);
        assertEquals(1, single.length());
        assertEquals(1, single.getJSONObject(0).optInt("locationNo1"));
    }

    @Test
    public void gbisParser_nonZeroResultCode_throws() {
        String errJson = "{\"response\":{\"msgHeader\":{\"resultCode\":4,\"resultMessage\":\"결과가 존재하지 않습니다.\"},\"msgBody\":{}}}";
        try {
            BusApi.gbisItems(errJson);
            fail("should throw");
        } catch (Exception e) {
            assertTrue(e.getMessage().contains("4"));
        }
    }

    @Test
    public void encKey_keepsEncodedKeyAndEncodesPlainKey() {
        assertEquals("abc%2Fdef", BusApi.encKey("abc%2Fdef"));
        assertTrue(BusApi.encKey("abc+def/ghi==").contains("%2B"));
    }

    @Test
    public void routePlan_jsonRoundTrip() {
        RoutePlan plan = new RoutePlan("출근", new java.util.ArrayList<RouteLeg>());
        RouteLeg bus = new RouteLeg();
        bus.type = RouteLeg.TYPE_BUS;
        bus.routeName = "1000";
        bus.routeId = "233000031";
        bus.routeSource = "GBIS";
        bus.fromName = "병점역후문";
        bus.toName = "병점역";
        bus.staOrder = 14;
        bus.lineColor = "#E53935";
        bus.stops.add(new StopPoint("병점역후문", 37.2068, 127.032, "200000078"));
        bus.stops.add(new StopPoint("병점역", 37.2069, 127.034, "200000079"));
        plan.legs.add(bus);

        RouteLeg sub = new RouteLeg();
        sub.type = RouteLeg.TYPE_SUBWAY;
        sub.lineId = "1";
        sub.lineName = "1호선";
        sub.lineColor = "#0052A4";
        sub.subwayId = 1001;
        sub.apiLineName = "1호선";
        sub.fromName = "병점";
        sub.toName = "서울";
        StopPoint a = new StopPoint("병점", 37.207, 127.033, "1001");
        a.express = true;
        sub.stops.add(a);
        StopPoint b = new StopPoint("서울", 37.5547, 126.9726, "1002");
        b.express = true;
        sub.stops.add(b);
        plan.legs.add(sub);

        String json = plan.toJsonString();
        RoutePlan back = RoutePlan.fromJson(json);
        assertNotNull(back);
        assertEquals("출근", back.name);
        assertEquals(2, back.legs.size());
        assertEquals(RouteLeg.TYPE_BUS, back.legs.get(0).type);
        assertEquals("1000", back.legs.get(0).routeName);
        assertEquals(14, back.legs.get(0).staOrder);
        assertEquals("GBIS", back.legs.get(0).routeSource);
        assertEquals(2, back.legs.get(0).stops.size());
        assertEquals("1호선", back.legs.get(1).lineName);
        assertEquals(1001, back.legs.get(1).subwayId);
        assertTrue(back.legs.get(1).stops.get(0).express);
        assertEquals("서울", back.legs.get(1).toName);
        assertTrue(back.summary().contains("1호선"));
        assertTrue(back.shortTitle().contains("병점"));
    }
}
