package com.mincheol.metrobusalarm;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.mincheol.metrobusalarm.core.BusArrivalFormatter;
import com.mincheol.metrobusalarm.core.BusSearchStatus;
import com.mincheol.metrobusalarm.data.AppPrefs;
import com.mincheol.metrobusalarm.data.BusStopSeed;
import com.mincheol.metrobusalarm.data.RouteStore;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.BusStop;
import com.mincheol.metrobusalarm.net.BusApi;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v2.3: 버스 정류장을 지도에서 찾아 출발/도착으로 바로 선택하는 화면.
 *
 * - 유료 지도 API 키 없이 안드로이드 내장 WebView + OpenStreetMap 타일(https://tile.openstreetmap.org)로 동작.
 * - 외부 CDN 라이브러리 없이 assets/bus_map.html 의 자체 경량 캔버스 지도(핀·라벨·내 위치·격자)로 그리며,
 *   타일이 차단/오프라인이어도 내장·검색·주변 정류장 좌표가 점과 라벨로 보이는 폴백 캔버스로 계속 동작한다.
 * - 내장 정류장 90곳 + 사용자가 직접 등록한 정류장 + 현재 위치/지도 중심 주변 정류장
 *   (경기 GBIS getBusStationAroundListv2 · 서울 getStationByPos) + 이름 검색 결과(GBIS·서울)를 핀으로 표시.
 * - 핀을 탭하면 정류장명 · 번호(ARS/ID) · [출발로 선택] / [도착으로 선택] 카드가 뜨고 결과를 MainActivity로 돌려준다.
 */
public class BusMapActivity extends AppCompatActivity {

    public static final String EXTRA_MY_LAT = "my_lat";
    public static final String EXTRA_MY_LNG = "my_lng";

    public static final String EXTRA_ROLE = "role";
    public static final String ROLE_BOARD = "board";
    public static final String ROLE_ALIGHT = "alight";

    public static final String EXTRA_STATION_ID = "station_id";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_MOBILE_NO = "mobile_no";
    public static final String EXTRA_REGION = "region";
    public static final String EXTRA_LAT = "lat";
    public static final String EXTRA_LNG = "lng";
    public static final String EXTRA_SOURCE = "source";

    private AppPrefs prefs;
    private WebView webView;
    private EditText searchEt;
    private TextView mapStatus, cardName, cardSub, cardArrivalsStatus;
    private View stopCard;
    private ScrollView cardArrivalsScroll;
    private LinearLayout cardArrivalsList;
    private Button cardBoard, cardAlight;
    private int arrivalSeq = 0;

    private final List<BusStop> baseStops = new ArrayList<>();      // 내장 90곳 + 직접 등록
    private final List<BusStop> nearbyStops = new ArrayList<>();    // 주변(GBIS/서울)
    private final List<BusStop> searchResults = new ArrayList<>();  // 온라인 이름 검색 결과
    private final List<BusStop> shown = new ArrayList<>();          // 지도에 보낸 순서 = JS 핀 인덱스

    private BusStop selectedStop = null;
    private double myLat = 0.0, myLng = 0.0;
    private boolean hasMyLoc = false;
    private boolean mapReady = false;
    private String query = "";
    private double lastNearLat = 0.0, lastNearLng = 0.0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable searchDebounce;
    private int searchSeq = 0;

    private class Bridge {
        @JavascriptInterface
        public void onMapReady() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    mapReady = true;
                    rebuildShown();
                    if (hasMyLoc) {
                        webView.evaluateJavascript("window.setMyLocation(" + myLat + "," + myLng + ")", null);
                        webView.evaluateJavascript("window.goMyLocation()", null);
                        fetchNearby(myLat, myLng);
                    } else {
                        fetchNearby(37.2065, 127.0330); // 병점 중심 기본 탐색
                    }
                }
            });
        }

        @JavascriptInterface
        public void onStopTap(final int index) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    handleStopTap(index);
                }
            });
        }

        @JavascriptInterface
        public void onViewport(final double lat, final double lng, final int zoom) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!prefs.getDataKey().isEmpty()) {
                        double d = SubwayRepository.haversineMeters(lat, lng, lastNearLat, lastNearLng);
                        if (lastNearLat == 0.0 || d > 1200.0) fetchNearby(lat, lng);
                    }
                }
            });
        }

        @JavascriptInterface
        public void toast(final String msg) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(BusMapActivity.this, msg == null ? "" : msg, Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.setUp(this);
        setContentView(R.layout.activity_bus_map);
        EdgeToEdge.applySystemBarPadding(findViewById(R.id.busMapRoot));

        prefs = new AppPrefs(this);
        findViewById(R.id.mapBackBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        searchEt = findViewById(R.id.mapSearchEt);
        mapStatus = findViewById(R.id.mapStatus);
        stopCard = findViewById(R.id.busStopCard);
        cardName = findViewById(R.id.busCardName);
        cardSub = findViewById(R.id.busCardSub);
        cardBoard = findViewById(R.id.busCardBoard);
        cardAlight = findViewById(R.id.busCardAlight);
        cardArrivalsStatus = findViewById(R.id.busCardArrivalsStatus);
        cardArrivalsScroll = findViewById(R.id.busCardArrivalsScroll);
        cardArrivalsList = findViewById(R.id.busCardArrivalsList);
        webView = findViewById(R.id.busMapWeb);

        Intent intent = getIntent();
        if (intent != null) {
            double la = intent.getDoubleExtra(EXTRA_MY_LAT, 0.0);
            double ln = intent.getDoubleExtra(EXTRA_MY_LNG, 0.0);
            if (la != 0.0 && ln != 0.0) {
                myLat = la;
                myLng = ln;
                hasMyLoc = true;
            }
        }
        if (!hasMyLoc) locateMe();

        // 내장 + 직접 등록 정류장
        baseStops.addAll(RouteStore.loadCustomStops(this));
        baseStops.addAll(BusStopSeed.load(this));

        cardBoard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                returnStop(ROLE_BOARD);
            }
        });
        cardAlight.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                returnStop(ROLE_ALIGHT);
            }
        });
        findViewById(R.id.busCardClose).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectedStop = null;
                arrivalSeq++;
                stopCard.setVisibility(View.GONE);
                if (webView != null) webView.evaluateJavascript("window.clearSelection()", null);
            }
        });
        findViewById(R.id.mapMyLocBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!hasMyLoc) locateMe();
                if (!hasMyLoc) {
                    Toast.makeText(BusMapActivity.this, "현재 위치를 확인할 수 없어요. 위치 권한을 허용해 주세요.", Toast.LENGTH_SHORT).show();
                    return;
                }
                webView.evaluateJavascript("window.setMyLocation(" + myLat + "," + myLng + ");window.goMyLocation();", null);
            }
        });

        searchDebounce = new Runnable() {
            @Override
            public void run() {
                rebuildShown();
                final String q = query.trim();
                if (!q.isEmpty()) {
                    doOnlineSearch(q);
                    if (shownSelectedCount() > 0) {
                        webView.evaluateJavascript("window.fitToStops()", null);
                    }
                }
            }
        };
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s == null ? "" : s.toString();
                ui.removeCallbacks(searchDebounce);
                ui.postDelayed(searchDebounce, 450L);
            }
        });
        searchEt.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    ui.removeCallbacks(searchDebounce);
                    query = searchEt.getText().toString();
                    searchDebounce.run();
                    InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.hideSoftInputFromWindow(searchEt.getWindowToken(), 0);
                    return true;
                }
                return false;
            }
        });

        setupWebView();
        mapStatus.setText(prefs.getDataKey().isEmpty()
                ? "내장·직접 등록 정류장만 표시 중 · 핀을 탭해 선택"
                : "내장 정류장 90곳 · 지도를 움직이면 주변 정류장을 불러와요");
    }

    private void locateMe() {
        try {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            Location l = null;
            try {
                l = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            } catch (Exception ignored) {
            }
            if (l == null) {
                try {
                    l = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                } catch (Exception ignored) {
                }
            }
            if (l != null) {
                myLat = l.getLatitude();
                myLng = l.getLongitude();
                hasMyLoc = true;
            }
        } catch (Exception ignored) {
        }
    }

    private void setupWebView() {
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setSupportZoom(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(false);
        webView.setBackgroundColor(Color.parseColor("#FFF9F2")); // v2.6 따뜻한 크림 라이트 지도
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // 외부 페이지 이동은 막는다 (지도 타일은 이미지 서브리소스라 여기로 오지 않음)
                return true;
            }
        });
        String html = loadHtml();
        webView.loadDataWithBaseURL("https://localhost/", html, "text/html", "utf-8", null);
    }

    private String loadHtml() {
        StringBuilder sb = new StringBuilder();
        try {
            InputStream is = getAssets().open("bus_map.html");
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    private static boolean matches(BusStop s, String qNoSpace) {
        if (s == null) return false;
        if (s.name != null && s.name.replace(" ", "").contains(qNoSpace)) return true;
        if (s.mobileNo != null && !s.mobileNo.isEmpty() && s.mobileNo.contains(qNoSpace)) return true;
        if (s.stationId != null && !s.stationId.isEmpty() && s.stationId.contains(qNoSpace)) return true;
        return false;
    }

    private int shownSelectedCount() {
        int n = 0;
        for (BusStop s : shown) {
            if (s.lat != 0.0 && s.lng != 0.0) n++;
        }
        return n;
    }

    /** 현재 검색어/주변 정보로 지도에 보낼 핀 목록을 다시 만들고 JS로 보낸다. */
    private void rebuildShown() {
        String q = query == null ? "" : query.trim().replace(" ", "");
        List<BusStop> out = new ArrayList<>();
        if (q.isEmpty()) {
            out.addAll(nearbyStops);
            out.addAll(baseStops);
        } else {
            for (BusStop s : searchResults) {
                if (matches(s, q)) out.add(s);
            }
            for (BusStop s : nearbyStops) {
                if (matches(s, q)) out.add(s);
            }
            for (BusStop s : baseStops) {
                if (matches(s, q)) out.add(s);
            }
        }
        shown.clear();
        Set<String> seen = new HashSet<>();
        for (BusStop s : out) {
            if (s == null || (s.lat == 0.0 && s.lng == 0.0)) continue;
            String key = (s.stationId != null && !s.stationId.isEmpty())
                    ? s.source + ":" + s.stationId
                    : s.name + "@" + Math.round(s.lat * 1e5) + "," + Math.round(s.lng * 1e5);
            if (seen.add(key)) shown.add(s);
        }
        selectedStop = null;
        stopCard.setVisibility(View.GONE);
        if (mapReady && webView != null) {
            JSONArray arr = new JSONArray();
            for (BusStop s : shown) arr.put(s.toJson());
            webView.evaluateJavascript("window.setStops(" + JSONObject.quote(arr.toString()) + ")", null);
        }
        if (q.isEmpty()) {
            mapStatus.setText(prefs.getDataKey().isEmpty()
                    ? "정류장 " + shown.size() + "곳 표시 중 · 핀을 탭해 선택 (내장·직접 등록)"
                    : "정류장 " + shown.size() + "곳 표시 중 · 핀을 탭해 출발/도착 선택");
        } else {
            mapStatus.setText("'" + query.trim() + "' 검색 결과 " + shown.size() + "곳 · 핀을 탭해 선택");
        }
    }

    private void handleStopTap(int index) {
        if (index < 0 || index >= shown.size()) {
            selectedStop = null;
            arrivalSeq++;
            stopCard.setVisibility(View.GONE);
            return;
        }
        selectedStop = shown.get(index);
        cardName.setText(selectedStop.name);
        cardSub.setText(selectedStop.subtitle());
        stopCard.setVisibility(View.VISIBLE);
        // v2.5: 핀을 탭하면 해당 정류장의 경유 버스 목록 + 실시간 도착 정보를 불러온다.
        loadStopArrivals(selectedStop);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /**
     * v2.5: 정류장 핀 탭 → 도착 정보 비동기 조회.
     * - 경기 GBIS(source GBIS, stationId) → BusApi.getGbisArrivals
     * - 서울(arsId=mobileNo 또는 서울 정류장) → BusApi.getSeoulArrivals
     * - 내장·직접 등록 정류장(ID 없음)은 이름으로 경기 → 서울 정류소를 찾아 조회
     * 빠르게 다른 핀을 누르면 arrivalSeq 로 이전 응답을 버린다.
     */
    private void loadStopArrivals(final BusStop stop) {
        final int seq = ++arrivalSeq;
        if (stop == null) return;
        cardArrivalsList.removeAllViews();
        cardArrivalsScroll.setVisibility(View.GONE);
        cardArrivalsStatus.setVisibility(View.VISIBLE);
        final String key = prefs.getDataKey();
        if (key == null || key.trim().isEmpty()) {
            cardArrivalsStatus.setText("공공데이터포털 키가 없어 실시간 도착 정보를 불러올 수 없어요. 설정에서 키를 넣어 주세요.");
            return;
        }
        cardArrivalsStatus.setText("🚌 " + stop.name + " 도착 정보를 불러오는 중…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<BusArrivalFormatter.Row> rows = new ArrayList<>();
                String err = null;
                String note = null;
                try {
                    boolean gbis = "GBIS".equals(stop.source) && stop.stationId != null && !stop.stationId.isEmpty();
                    boolean seoul = "SEOUL".equals(stop.source) && stop.mobileNo != null && !stop.mobileNo.isEmpty();
                    if (gbis) {
                        for (BusApi.BusArrival a : BusApi.getGbisArrivals(key, stop.stationId)) {
                            rows.add(BusArrivalFormatter.fromGbis(a));
                        }
                    } else if (seoul) {
                        for (BusApi.SeoulStopArrival a : BusApi.getSeoulArrivals(key, stop.mobileNo)) {
                            rows.add(BusArrivalFormatter.fromSeoul(a));
                        }
                    } else {
                        // ID가 없는 내장·직접 등록 정류장: 이름으로 경기 GBIS → 서울 순으로 정류소를 찾는다
                        BusStop resolved = null;
                        boolean resolvedSeoul = false;
                        try {
                            resolved = nearestStop(stop, BusApi.searchGbisStations(key, stop.name));
                        } catch (Exception e) {
                            err = shortMsg(e);
                        }
                        if (resolved == null) {
                            try {
                                BusStop sBest = nearestStop(stop, BusApi.searchSeoulStations(key, stop.name));
                                if (sBest != null && sBest.mobileNo != null && !sBest.mobileNo.isEmpty()) {
                                    resolved = sBest;
                                    resolvedSeoul = true;
                                }
                            } catch (Exception e) {
                                if (err == null) err = shortMsg(e);
                            }
                        }
                        if (resolved == null) {
                            note = "이 정류장은 온라인 정류소 ID를 찾지 못해 도착 정보를 볼 수 없어요"
                                    + (err == null ? "" : " (" + shortMsg(err) + ")")
                                    + ". 경기·서울 검색 결과에서 정류장을 골라 주세요.";
                        } else if (resolvedSeoul) {
                            for (BusApi.SeoulStopArrival a : BusApi.getSeoulArrivals(key, resolved.mobileNo)) {
                                rows.add(BusArrivalFormatter.fromSeoul(a));
                            }
                        } else {
                            for (BusApi.BusArrival a : BusApi.getGbisArrivals(key, resolved.stationId)) {
                                rows.add(BusArrivalFormatter.fromGbis(a));
                            }
                        }
                    }
                } catch (Exception e) {
                    err = shortMsg(e);
                }
                final String ferr = err;
                final String fnote = note;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != arrivalSeq) return;
                        if (isFinishing() || isDestroyed()) return;
                        if (selectedStop != stop || stopCard.getVisibility() != View.VISIBLE) return;
                        renderStopArrivals(rows, ferr, fnote);
                    }
                });
            }
        }).start();
    }

    private static String shortMsg(Exception e) {
        if (e == null) return "";
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) m = e.getClass().getSimpleName();
        return shortMsg(m);
    }

    private static String shortMsg(String msg) {
        if (msg == null) return "";
        String m = msg.replace('\n', ' ').trim();
        return m.length() > 80 ? m.substring(0, 80) + "…" : m;
    }

    private static BusStop nearestStop(BusStop target, List<BusStop> cands) {
        if (target == null || cands == null || cands.isEmpty()) return null;
        String tn = target.name == null ? "" : target.name.replace(" ", "");
        BusStop best = null;
        double bestD = Double.MAX_VALUE;
        for (BusStop c : cands) {
            if (c == null) continue;
            boolean nameEq = c.name != null && c.name.replace(" ", "").equals(tn);
            double d;
            if (target.lat != 0.0 && c.lat != 0.0) {
                d = SubwayRepository.haversineMeters(target.lat, target.lng, c.lat, c.lng);
            } else {
                d = nameEq ? 0.0 : Double.MAX_VALUE;
            }
            if (!(nameEq || d < 400.0)) continue;
            if (!nameEq && d > 0.0) d += 1.0; // 같은 이름이면 거리보다 우선
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        return best;
    }

    private void renderStopArrivals(List<BusArrivalFormatter.Row> rows, String err, String note) {
        cardArrivalsList.removeAllViews();
        if (note != null) {
            cardArrivalsStatus.setText(note);
            cardArrivalsScroll.setVisibility(View.GONE);
            return;
        }
        if (err != null) {
            cardArrivalsStatus.setText("도착 정보를 불러오지 못했어요 · " + err);
            cardArrivalsScroll.setVisibility(View.GONE);
            return;
        }
        if (rows == null || rows.isEmpty()) {
            cardArrivalsStatus.setText("이 정류장에 도착 예정인 버스가 없어요 (운행 시간이 아닐 수 있어요).");
            cardArrivalsScroll.setVisibility(View.GONE);
            return;
        }
        cardArrivalsStatus.setText("🚌 경유 버스 " + rows.size() + "개 · 실시간 도착 정보");
        int limit = Math.min(rows.size(), 8);
        for (int i = 0; i < limit; i++) {
            BusArrivalFormatter.Row r = rows.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(4), 0, dp(4));

            TextView t1 = new TextView(this);
            t1.setText(r.route + (r.ended ? " · 운행 종료" : ""));
            t1.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            t1.setTextSize(13.5f);
            t1.setTypeface(null, android.graphics.Typeface.BOLD);
            row.addView(t1);

            StringBuilder sb = new StringBuilder();
            sb.append(r.arrival.isEmpty() ? "도착 정보 없음" : r.arrival);
            if (r.stops != null && !r.stops.isEmpty() && !r.stops.equals(r.arrival)) {
                sb.append(" · ").append(r.stops);
            }
            if (r.extra != null && !r.extra.isEmpty()) {
                sb.append(" · ").append(r.extra);
            }
            TextView t2 = new TextView(this);
            t2.setText(sb.toString());
            boolean soon = r.arrival != null && r.arrival.contains("곧");
            t2.setTextColor(ContextCompat.getColor(this, r.ended ? R.color.danger : (soon ? R.color.ok : R.color.warn)));
            t2.setTextSize(12.5f);
            row.addView(t2);

            cardArrivalsList.addView(row);
        }
        cardArrivalsScroll.setVisibility(View.VISIBLE);
        // 카드가 화면을 다 덮지 않도록 최대 4줄 높이로 제한하고 나머지는 스크롤
        android.view.ViewGroup.LayoutParams lp = cardArrivalsScroll.getLayoutParams();
        lp.height = dp(46) * Math.min(limit, 4) + dp(16);
        cardArrivalsScroll.setLayoutParams(lp);
    }

    private void returnStop(String role) {
        if (selectedStop == null) return;
        Intent data = new Intent();
        data.putExtra(EXTRA_ROLE, role);
        data.putExtra(EXTRA_STATION_ID, selectedStop.stationId);
        data.putExtra(EXTRA_NAME, selectedStop.name);
        data.putExtra(EXTRA_MOBILE_NO, selectedStop.mobileNo);
        data.putExtra(EXTRA_REGION, selectedStop.regionName);
        data.putExtra(EXTRA_LAT, selectedStop.lat);
        data.putExtra(EXTRA_LNG, selectedStop.lng);
        data.putExtra(EXTRA_SOURCE, selectedStop.source);
        setResult(RESULT_OK, data);
        finish();
    }

    private void doOnlineSearch(final String q) {
        final String key = prefs.getDataKey();
        if (key.isEmpty()) return;
        final int seq = ++searchSeq;
        final List<BusStop> gbisFound = new ArrayList<>();
        final List<BusStop> seoulFound = new ArrayList<>();
        final boolean[] done = new boolean[]{false, false};
        final int[] counts = new int[]{0, 0};
        final String[] errs = new String[]{null, null};
        mapStatus.setText("'" + q + "' " + BusSearchStatus.build(false, 0, null, false, 0, null));
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                if (seq != searchSeq) return;
                if (isFinishing() || isDestroyed()) return;
                if (!q.equals(query.trim())) return;
                searchResults.clear();
                searchResults.addAll(gbisFound);
                searchResults.addAll(seoulFound);
                rebuildShown();
                mapStatus.setText("'" + q + "' · " + BusSearchStatus.build(done[0], counts[0], errs[0],
                        done[1], counts[1], errs[1]));
                if (!searchResults.isEmpty() && mapReady) {
                    webView.evaluateJavascript("window.fitToStops()", null);
                }
            }
        };
        // v2.5: 경기 GBIS 와 서울 버스를 병렬 호출 → 서울 타임아웃이어도 경기 결과(예: 동탄)는 먼저 뜸
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<BusStop> got = new ArrayList<>();
                String err = null;
                try {
                    got.addAll(BusApi.searchGbisStations(key, q));
                } catch (Exception e) {
                    err = shortMsg(e);
                }
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != searchSeq) return;
                        gbisFound.clear();
                        gbisFound.addAll(got);
                        counts[0] = got.size();
                        errs[0] = ferr;
                        done[0] = true;
                        apply.run();
                    }
                });
            }
        }).start();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<BusStop> got = new ArrayList<>();
                String err = null;
                try {
                    got.addAll(BusApi.searchSeoulStations(key, q));
                } catch (Exception e) {
                    err = shortMsg(e);
                }
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != searchSeq) return;
                        seoulFound.clear();
                        seoulFound.addAll(got);
                        counts[1] = got.size();
                        errs[1] = ferr;
                        done[1] = true;
                        apply.run();
                    }
                });
            }
        }).start();
    }

    private void fetchNearby(final double lat, final double lng) {
        final String key = prefs.getDataKey();
        if (key.isEmpty()) return;
        lastNearLat = lat;
        lastNearLng = lng;
        // v2.5: 경기 GBIS 와 서울 주변 정류장을 병렬로 불러와 먼저 도착한 쪽을 즉시 반영
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<BusStop> found = new ArrayList<>();
                try {
                    found.addAll(BusApi.getGbisAround(key, lat, lng));
                } catch (Exception ignored) {
                }
                if (!found.isEmpty()) mergeNearbyStops(found);
            }
        }).start();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<BusStop> found = new ArrayList<>();
                try {
                    found.addAll(BusApi.getSeoulAround(key, lat, lng, 800));
                } catch (Exception ignored) {
                }
                if (!found.isEmpty()) mergeNearbyStops(found);
            }
        }).start();
    }

    private void mergeNearbyStops(final List<BusStop> found) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                Set<String> existing = new HashSet<>();
                for (BusStop s : nearbyStops) existing.add(dedupeKey(s));
                boolean added = false;
                for (BusStop s : found) {
                    if (s == null || (s.lat == 0.0 && s.lng == 0.0)) continue;
                    if (existing.add(dedupeKey(s))) {
                        nearbyStops.add(s);
                        added = true;
                    }
                }
                if (!added) return;
                String q = query == null ? "" : query.trim().replace(" ", "");
                if (q.isEmpty()) rebuildShown();
            }
        });
    }

    private static String dedupeKey(BusStop s) {
        if (s == null) return "";
        if (s.stationId != null && !s.stationId.isEmpty()) return s.source + ":" + s.stationId;
        return s.name + "@" + Math.round(s.lat * 1e5) + "," + Math.round(s.lng * 1e5);
    }

    @Override
    protected void onDestroy() {
        arrivalSeq++;
        ui.removeCallbacks(searchDebounce);
        if (webView != null) {
            try {
                webView.removeJavascriptInterface("Android");
                webView.destroy();
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }
}
