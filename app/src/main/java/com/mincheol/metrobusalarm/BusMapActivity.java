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
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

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
    private TextView mapStatus, cardName, cardSub;
    private View stopCard;
    private Button cardBoard, cardAlight;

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
        webView.setBackgroundColor(Color.parseColor("#070B16"));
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
            stopCard.setVisibility(View.GONE);
            return;
        }
        selectedStop = shown.get(index);
        cardName.setText(selectedStop.name);
        cardSub.setText(selectedStop.subtitle());
        stopCard.setVisibility(View.VISIBLE);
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
        mapStatus.setText("'" + q + "' 온라인 검색 중… (경기도 · 서울)");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<BusStop> found = new ArrayList<>();
                try {
                    found.addAll(BusApi.searchGbisStations(key, q));
                } catch (Exception ignored) {
                }
                try {
                    found.addAll(BusApi.searchSeoulStations(key, q));
                } catch (Exception ignored) {
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != searchSeq) return;
                        if (!q.equals(query.trim())) return;
                        searchResults.clear();
                        searchResults.addAll(found);
                        rebuildShown();
                        if (!searchResults.isEmpty() && mapReady) {
                            webView.evaluateJavascript("window.fitToStops()", null);
                        }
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
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<BusStop> found = new ArrayList<>();
                try {
                    found.addAll(BusApi.getGbisAround(key, lat, lng));
                } catch (Exception ignored) {
                }
                try {
                    found.addAll(BusApi.getSeoulAround(key, lat, lng, 800));
                } catch (Exception ignored) {
                }
                if (found.isEmpty()) return;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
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
                        if (added) rebuildShown();
                    }
                });
            }
        }).start();
    }

    private static String dedupeKey(BusStop s) {
        if (s == null) return "";
        if (s.stationId != null && !s.stationId.isEmpty()) return s.source + ":" + s.stationId;
        return s.name + "@" + Math.round(s.lat * 1e5) + "," + Math.round(s.lng * 1e5);
    }

    @Override
    protected void onDestroy() {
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
