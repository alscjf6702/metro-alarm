package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.mincheol.metrobusalarm.core.BusArrivalFormatter;
import com.mincheol.metrobusalarm.core.BusSearchStatus;
import com.mincheol.metrobusalarm.net.BusApi;
import com.mincheol.metrobusalarm.net.SeoulSubwayApi;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * v2.5: 서울 버스 연결 오류 원인 보정 + 정류장 도착정보/검색 상태 테스트.
 *  - 타임아웃 connect=8000 / read=10000
 *  - ws.bus.go.kr 은 https(443) 폴백 없이 http 오류를 그대로 노출
 *  - 일반 http API는 실패 시 'http 오류 / https 오류' 두 원인을 함께 보존
 *  - BusApi(XML)는 Accept 와일드카드 사용, JSON API는 application/json 유지
 *  - 서울 버스 getStationByUid XML 파싱 · 도착정보 포매터 · 검색 상태 문구
 */
public class SeoulBusErrorTest {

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
    public void timeouts_areIncreasedTo8000_10000() {
        assertEquals(8000, SeoulSubwayApi.CONNECT_TIMEOUT_MS);
        assertEquals(10000, SeoulSubwayApi.READ_TIMEOUT_MS);
    }

    @Test
    public void schemeCandidates_seoulBusHost_neverFallsBackToHttps443() {
        String bus = "http://ws.bus.go.kr/api/rest/stationinfo/getStationByUid?serviceKey=x&arsId=12345";
        String[] c = SeoulSubwayApi.schemeCandidates(bus);
        assertEquals("ws.bus.go.kr 은 http:// 한 번만 시도", 1, c.length);
        assertEquals(bus, c[0]);
        // 대문자/다른 경로도 동일 호스트면 폴백 금지
        String[] c2 = SeoulSubwayApi.schemeCandidates("https://WS.BUS.GO.KR/api/rest/arrive/x");
        assertEquals(1, c2.length);
    }

    @Test
    public void schemeCandidates_otherHosts_keepSchemeFallback() {
        String seoulSubway = "http://swopenapi.seoul.go.kr/api/subway/KEY/json/realtimeStationArrival/0/30/서울";
        String[] a = SeoulSubwayApi.schemeCandidates(seoulSubway);
        assertEquals(2, a.length);
        assertEquals(seoulSubway, a[0]);
        assertEquals("https://swopenapi.seoul.go.kr/api/subway/KEY/json/realtimeStationArrival/0/30/서울", a[1]);

        String gbis = "https://apis.data.go.kr/6410000/busstationservice/v2/getBusStationListv2?format=json";
        String[] b = SeoulSubwayApi.schemeCandidates(gbis);
        assertEquals(2, b.length);
        assertEquals(gbis, b[0]);
        assertTrue(b[1].startsWith("http://apis.data.go.kr/"));
    }

    @Test
    public void dualFailure_keepsOriginalHttpError_andHttpsFallbackError() {
        IOException first = new IOException("connect timed out");
        IOException second = new IOException("failed to connect to ws.bus.go.kr/175.193.202.140 (port 443) after 8000ms");
        String msg = SeoulSubwayApi.formatDualFailure(
                "http://ws.bus.go.kr/api/rest/x", first,
                "https://ws.bus.go.kr/api/rest/x", second);
        assertTrue("http 오류 보존: " + msg, msg.contains("http 오류: connect timed out"));
        assertTrue("https 오류 보존: " + msg, msg.contains("https 오류: failed to connect"));
        assertTrue("두 오류 구분자", msg.contains(" / "));

        // https가 먼저인 API(공공데이터포털)는 라벨 순서가 반대
        String msg2 = SeoulSubwayApi.formatDualFailure(
                "https://apis.data.go.kr/x", new IOException("SSLHandshakeException"),
                "http://apis.data.go.kr/x", new IOException("HTTP 500 · boom"));
        assertTrue(msg2, msg2.startsWith("https 오류: SSLHandshakeException / http 오류: HTTP 500"));
    }

    @Test
    public void httpGet_realHttp500_fallbackFailure_reportsBothErrors() throws Exception {
        MiniHttpServer server = new MiniHttpServer(500, "bus server error");
        try {
            String url = "http://127.0.0.1:" + server.port() + "/fail";
            try {
                SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY);
                fail("HTTP 500 이면 예외가 나야 한다");
            } catch (IOException e) {
                String msg = e.getMessage() == null ? "" : e.getMessage();
                assertTrue("원래 http 500 원인 보존: " + msg, msg.contains("HTTP 500") && msg.contains("bus server error"));
                assertTrue("https 폴백 오류도 함께 표시: " + msg, msg.contains("http 오류:") && msg.contains("/ https 오류:"));
            }
        } finally {
            server.close();
        }
    }

    @Test
    public void httpGet_sendsJsonAcceptByDefault_andWildcardForXmlApis() throws Exception {
        MiniHttpServer server = new MiniHttpServer(200, "OK");
        try {
            String url = "http://127.0.0.1:" + server.port() + "/ok";
            server.lastAccept.set(null);
            assertEquals("OK", SeoulSubwayApi.httpGet(url));
            assertEquals("application/json", server.lastAccept.get());
            server.lastAccept.set(null);
            assertEquals("OK", SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY));
            assertEquals("*/*", server.lastAccept.get());
            assertEquals("*/*", SeoulSubwayApi.ACCEPT_ANY);
        } finally {
            server.close();
        }
    }

    /** JDK httpserver 모듈 없이도 동작하는 초소형 로컬 HTTP 서버 (unit test 전용). */
    private static class MiniHttpServer {
        final ServerSocket ss;
        final int status;
        final String body;
        final AtomicReference<String> lastAccept = new AtomicReference<String>();
        volatile boolean running = true;
        final Thread thread;

        MiniHttpServer(final int status, final String body) throws IOException {
            this.status = status;
            this.body = body;
            this.ss = new ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"));
            this.thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (running) {
                        Socket s = null;
                        try {
                            s = ss.accept();
                            s.setSoTimeout(2000);
                            java.io.InputStream in = s.getInputStream();
                            StringBuilder head = new StringBuilder();
                            int prev = -1, c;
                            while ((c = in.read()) >= 0) {
                                head.append((char) c);
                                if (head.length() > 8192) break;
                                if (head.length() >= 4 && head.substring(head.length() - 4).equals("\r\n\r\n")) break;
                            }
                            String raw = head.toString();
                            if (!raw.startsWith("GET ")) {
                                // TLS ClientHello 등은 즉시 닫아 핸드셰이크 실패를 유도
                                s.close();
                                continue;
                            }
                            for (String line : raw.split("\r\n")) {
                                int idx = line.indexOf(':');
                                if (idx > 0 && line.substring(0, idx).trim().equalsIgnoreCase("Accept")) {
                                    lastAccept.set(line.substring(idx + 1).trim());
                                }
                            }
                            byte[] b = body.getBytes("UTF-8");
                            String resp = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : "Internal Server Error") + "\r\n"
                                    + "Content-Type: text/plain; charset=utf-8\r\n"
                                    + "Content-Length: " + b.length + "\r\n"
                                    + "Connection: close\r\n\r\n";
                            OutputStream os = s.getOutputStream();
                            os.write(resp.getBytes("UTF-8"));
                            os.write(b);
                            os.flush();
                        } catch (Exception ignored) {
                        } finally {
                            if (s != null) try { s.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        int port() {
            return ss.getLocalPort();
        }

        void close() {
            running = false;
            try { ss.close(); } catch (Exception ignored) {}
        }
    }

    @Test
    public void busApi_usesWildcardAccept_forAllXmlAndJsonBusCalls() throws Exception {
        String bus = readFile("src/main/java/com/mincheol/metrobusalarm/net/BusApi.java");
        assertFalse("BusApi에 JSON 전용 Accept 로 호출하는 httpGet(url)이 남아 있으면 안 된다",
                bus.contains("SeoulSubwayApi.httpGet(url)"));
        assertTrue("BusApi 호출은 ACCEPT_ANY 사용", bus.contains("SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY)"));
        assertEquals("ACCEPT_ANY 사용 횟수(기존 11 + 신규 서울 도착 1 = 12)", 12,
                count(bus, "SeoulSubwayApi.httpGet(url, SeoulSubwayApi.ACCEPT_ANY)"));
        assertTrue("서울 버스 http://ws.bus.go.kr 유지", bus.contains("http://ws.bus.go.kr/api/rest/"));
        assertFalse("https ws.bus.go.kr 금지", bus.contains("https://ws.bus.go.kr"));
    }

    @Test
    public void seoulBusErrorSource_noLongerOverwritesFirstErrorWithLast() throws Exception {
        String api = readFile("src/main/java/com/mincheol/metrobusalarm/net/SeoulSubwayApi.java");
        assertTrue("두 오류를 합쳐 보여 주는 formatDualFailure 사용", api.contains("formatDualFailure(primaryUrl, primaryErr, fallbackUrl, fallbackErr)"));
        assertTrue("ws.bus.go.kr https 폴백 제외", api.contains("SEOUL_BUS_HOST = \"ws.bus.go.kr\""));
        assertFalse("기존 'last = e' 단독 덮어쓰기 제거", api.contains("last = e;"));
        assertTrue("타임아웃 상수 사용", api.contains("setConnectTimeout(CONNECT_TIMEOUT_MS)") && api.contains("setReadTimeout(READ_TIMEOUT_MS)"));
    }

    @Test
    public void seoulStopArrivalsXml_parsesBusList() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<ServiceResult><comMsgHeader/><msgHeader><headerCd>0</headerCd><headerMsg>정상적으로 처리되었습니다.</headerMsg></msgHeader>"
                + "<msgBody><itemCount>2</itemCount>"
                + "<itemList><rtNm>360</rtNm><busRouteAbrv>360</busRouteAbrv><busRouteId>100100360</busRouteId>"
                + "<arrmsg1>3분 20초후[2번째 전]</arrmsg1><arrmsg2>12분 5초후[6번째 전]</arrmsg2>"
                + "<adirection>복정역</adirection><staOrd>12</staOrd><firstTm>0400</firstTm><lastTm>2300</lastTm></itemList>"
                + "<itemList><rtNm>143</rtNm><busRouteAbrv>143</busRouteAbrv><busRouteId>100100143</busRouteId>"
                + "<arrmsg1>곧 도착</arrmsg1><arrmsg2>운행종료</arrmsg2><adirection>정릉</adirection></itemList>"
                + "</msgBody></ServiceResult>";
        List<BusApi.SeoulStopArrival> list = BusApi.parseSeoulStopArrivalsXml(xml);
        assertEquals(2, list.size());
        BusApi.SeoulStopArrival a = list.get(0);
        assertEquals("360", a.rtNm);
        assertEquals("360번", a.routeLabel());
        assertEquals("복정역", a.adirection);
        assertEquals("운행 중", a.statusLabel());

        BusArrivalFormatter.Row r = BusArrivalFormatter.fromSeoul(a);
        assertEquals("360번 · 복정역 방면", r.route);
        assertEquals("약 3분 후", r.arrival);
        assertEquals("2정류장 전", r.stops);
        assertFalse(r.ended);
        assertTrue("다음 버스 안내: " + r.extra, r.extra.contains("다음 버스") && r.extra.contains("약 12분 후"));

        BusApi.SeoulStopArrival b = list.get(1);
        BusArrivalFormatter.Row r2 = BusArrivalFormatter.fromSeoul(b);
        assertEquals("143번 · 정릉 방면", r2.route);
        assertEquals("곧 도착", r2.arrival);
    }

    @Test
    public void gbisArrivalFormatter_formatsMinutesStopsAndStopped() {
        BusApi.BusArrival a = new BusApi.BusArrival();
        a.routeName = "1000";
        a.routeDestName = "서울역";
        a.predictTime1 = 3;
        a.locationNo1 = 2;
        a.stationNm1 = "병점역사거리";
        a.flag = "RUN";
        BusArrivalFormatter.Row r = BusArrivalFormatter.fromGbis(a);
        assertEquals("1000번 · 서울역 방면", r.route);
        assertEquals("약 3분 후", r.arrival);
        assertEquals("2정류장 전", r.stops);
        assertEquals("운행 중", r.status);
        assertFalse(r.ended);

        BusApi.BusArrival stop = new BusApi.BusArrival();
        stop.routeName = "65";
        stop.flag = "STOP";
        stop.locationNo1 = 1;
        BusArrivalFormatter.Row r2 = BusArrivalFormatter.fromGbis(stop);
        assertEquals("65번", r2.route);
        assertTrue(r2.ended);
        assertEquals("운행 종료", r2.arrival);
        assertEquals("운행 종료", r2.status);
    }

    @Test
    public void busSearchStatus_showsGbisImmediately_andExplainsSeoulTimeout() {
        // 경기 결과가 먼저 오고 서울은 아직 검색 중
        String s1 = BusSearchStatus.build(true, 8, null, false, 0, null, 0);
        assertTrue(s1, s1.contains("경기 8건"));
        assertTrue(s1, s1.contains("서울 검색 중…"));
        assertFalse(s1, s1.contains("결과 없음"));

        // 서울이 타임아웃 실패해도 경기 결과는 유지되며 원인이 표시된다
        String s2 = BusSearchStatus.build(true, 8, null, true, 0, "failed to connect to ws.bus.go.kr (port 443) after 8000ms", 0);
        assertTrue(s2, s2.contains("경기 8건"));
        assertTrue(s2, s2.contains("서울 실패(") && s2.contains("ws.bus.go.kr"));
        assertFalse("경기 결과가 있으면 결과 없음이 아니다", s2.contains("검색 결과 없음"));

        // 양쪽 다 0건이면 이유를 안내
        String s3 = BusSearchStatus.build(true, 0, null, true, 0, "timeout", 0);
        assertTrue(s3, s3.startsWith("온라인 검색 결과 없음"));
        assertTrue(s3, s3.contains("경기 0건") && s3.contains("서울 실패(timeout)"));
        assertTrue(s3, s3.contains("다른 검색어"));

        // 경기 실패 + 서울 결과
        String s4 = BusSearchStatus.build(true, 0, "timeout", true, 3, null, 2);
        assertTrue(s4, s4.contains("경기 실패(timeout)") && s4.contains("서울 3건"));
        assertTrue(s4, s4.contains("기본 목록 2곳"));

        // 긴 오류 메시지는 줄임
        StringBuilder longErr = new StringBuilder();
        for (int i = 0; i < 10; i++) longErr.append("very long error ");
        String s5 = BusSearchStatus.build(true, 1, null, true, 0, longErr.toString(), 0);
        assertTrue(s5.length() < 220);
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
