package com.mincheol.metrobusalarm;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.mincheol.metrobusalarm.core.AlarmState;
import com.mincheol.metrobusalarm.core.BusSearchStatus;
import com.mincheol.metrobusalarm.core.FavoriteOrder;
import com.mincheol.metrobusalarm.core.RouteReverser;
import com.mincheol.metrobusalarm.core.StatusFormatter;
import com.mincheol.metrobusalarm.data.AppPrefs;
import com.mincheol.metrobusalarm.data.BusStopSeed;
import com.mincheol.metrobusalarm.data.RouteStore;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.BusStop;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.RoutePlan;
import com.mincheol.metrobusalarm.model.StopPoint;
import com.mincheol.metrobusalarm.net.BusApi;
import com.mincheol.metrobusalarm.net.SeoulSubwayApi;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends AppCompatActivity {
    private static final int REQ_PERMS = 100;
    private static final int REQ_BUS_MAP = 200;

    private AppPrefs prefs;
    private SubwayRepository repo;
    private boolean wideLayout = false;
    private int currentTab = 0;

    // banner (v2.3: 일반 탭 = 전체 배너 / 내 열차 탭 = 컴팩트 1줄 상태 바)
    private LinearLayout activeBanner;
    private View bannerFull, bannerCompact;
    private TextView bannerBadge, bannerTitle, bannerStatus, bannerEta, bannerMatch;
    private TextView bannerCompactBadge, bannerCompactText, bannerCompactDismiss, bannerCompactStop;

    // header / tabs / fullscreen (v2.3)
    private View mainRoot, headerBar, tabBar, planPaneWrapper;
    private TextView headerTitle, headerSubtitle;
    private boolean fullscreenMap = false;

    // tabs / panels
    private TextView tabSubway, tabBus, tabPlan, tabTrain;
    private View subwayPanel, busPanel, planPanel, trainPanel;

    // subway
    private String subwayFrom = null;
    private String subwayTo = null;
    private List<RouteLeg> pendingLegs = null;
    private TextView subwayFromValue, subwayToValue, subwaySearchStatus;
    private LinearLayout subwayResultBox;
    private Button subwayStartBtn, subwayAddBtn;

    // 지하철 역 실시간 도착정보 (v2.2)
    private View subwayArrivalCard;
    private TextView subwayArrivalTitle, subwayArrivalStatus;
    private LinearLayout subwayArrivalRows;
    private String arrivalStationName = "";
    private int arrivalSeq = 0;

    // 내 열차 (v2.3: 2줄 요약 카드 + 지도 60~70% + 전체 화면 노선도)
    private TextView trainPosText, trainSummaryDetail, trainSelectedStation;
    private View trainSummaryCard, trainChipsScroll, trainControlRow, mapContainer, fullscreenBar;
    private TextView fullscreenBarText, fullscreenCloseBtn;
    private MetroMapView metroMap;
    private LinearLayout trainFilterChips;
    private String lineFilter = null; // null=전체, "MINE"=내 노선, 또는 lineId
    private final Runnable hideSelectedRunnable = new Runnable() {
        @Override
        public void run() {
            if (trainSelectedStation != null) trainSelectedStation.setVisibility(View.GONE);
        }
    };

    // bus
    private TextView busStatus, busKeyNotice;
    private BusStop pendingBoardStop = null;
    private List<BusStop> seedStops = null;
    private int stopSearchSeq = 0;

    // plan
    private RoutePlan draft;
    private LinearLayout draftLegsBox, favoritesBox;
    private TextView draftEmpty, favEmpty;
    private Button planReverseBtn;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable uiTick = new Runnable() {
        @Override
        public void run() {
            refreshBanner();
            if (currentTab == 3) refreshTrainTab();
            uiHandler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashGuard.install(this);
        EdgeToEdge.setUp(this);
        setContentView(R.layout.activity_main);
        EdgeToEdge.applySystemBarPadding(findViewById(R.id.mainRoot));
        prefs = new AppPrefs(this);
        repo = SubwayRepository.get(this);
        wideLayout = getResources().getConfiguration().screenWidthDp >= 600;

        bindViews();
        setupHeader();
        setupBanner();
        setupTabs();
        setupSubway();
        setupBus();
        setupPlan();
        setupTrain();

        draft = RouteStore.loadDraft(this);
        renderAll();
        selectTab(0);
        refreshBanner();
        requestPermissionsIfNeeded();
        CrashGuard.showLastCrashDialogIfAny(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (draft == null) draft = RouteStore.loadDraft(this);
        renderBusNotice();
        refreshBanner();
        uiHandler.post(uiTick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(uiTick);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int color(int res) {
        return ContextCompat.getColor(this, res);
    }

    private void bindViews() {
        mainRoot = findViewById(R.id.mainRoot);
        headerBar = findViewById(R.id.headerBar);
        headerTitle = findViewById(R.id.headerTitle);
        headerSubtitle = findViewById(R.id.headerSubtitle);
        tabBar = findViewById(R.id.tabBar);
        planPaneWrapper = findViewById(R.id.planPaneWrapper); // sw600dp 레이아웃에만 있음

        activeBanner = findViewById(R.id.activeBanner);
        bannerFull = findViewById(R.id.bannerFull);
        bannerCompact = findViewById(R.id.bannerCompact);
        bannerBadge = findViewById(R.id.bannerBadge);
        bannerTitle = findViewById(R.id.bannerTitle);
        bannerStatus = findViewById(R.id.bannerStatus);
        bannerEta = findViewById(R.id.bannerEta);
        bannerMatch = findViewById(R.id.bannerMatch);
        bannerCompactBadge = findViewById(R.id.bannerCompactBadge);
        bannerCompactText = findViewById(R.id.bannerCompactText);
        bannerCompactDismiss = findViewById(R.id.bannerCompactDismiss);
        bannerCompactStop = findViewById(R.id.bannerCompactStop);

        tabSubway = findViewById(R.id.tabSubway);
        tabBus = findViewById(R.id.tabBus);
        tabPlan = findViewById(R.id.tabPlan);
        tabTrain = findViewById(R.id.tabTrain);
        subwayPanel = findViewById(R.id.subwayPanel);
        busPanel = findViewById(R.id.busPanel);
        planPanel = findViewById(R.id.planPanel);
        trainPanel = findViewById(R.id.trainPanel);

        subwayFromValue = findViewById(R.id.subwayFromValue);
        subwayToValue = findViewById(R.id.subwayToValue);
        subwaySearchStatus = findViewById(R.id.subwaySearchStatus);
        subwayResultBox = findViewById(R.id.subwayResultBox);
        subwayStartBtn = findViewById(R.id.subwayStartBtn);
        subwayAddBtn = findViewById(R.id.subwayAddBtn);

        subwayArrivalCard = findViewById(R.id.subwayArrivalCard);
        subwayArrivalTitle = findViewById(R.id.subwayArrivalTitle);
        subwayArrivalStatus = findViewById(R.id.subwayArrivalStatus);
        subwayArrivalRows = findViewById(R.id.subwayArrivalRows);

        trainPosText = findViewById(R.id.trainPosText);
        trainSummaryDetail = findViewById(R.id.trainSummaryDetail);
        trainSelectedStation = findViewById(R.id.trainSelectedStation);
        trainSummaryCard = findViewById(R.id.trainSummaryCard);
        trainChipsScroll = findViewById(R.id.trainChipsScroll);
        trainControlRow = findViewById(R.id.trainControlRow);
        mapContainer = findViewById(R.id.mapContainer);
        fullscreenBar = findViewById(R.id.fullscreenBar);
        fullscreenBarText = findViewById(R.id.fullscreenBarText);
        fullscreenCloseBtn = findViewById(R.id.fullscreenCloseBtn);
        metroMap = findViewById(R.id.metroMap);
        trainFilterChips = findViewById(R.id.trainFilterChips);

        busStatus = findViewById(R.id.busStatus);
        busKeyNotice = findViewById(R.id.busKeyNotice);

        draftEmpty = findViewById(R.id.draftEmpty);
        favEmpty = findViewById(R.id.favEmpty);
        draftLegsBox = findViewById(R.id.draftLegsBox);
        favoritesBox = findViewById(R.id.favoritesBox);
        planReverseBtn = findViewById(R.id.planReverseBtn);
    }

    private void setupHeader() {
        findViewById(R.id.settingsBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
    }

    private void setupBanner() {
        findViewById(R.id.bannerDismiss).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendServiceAction(AlarmForegroundService.ACTION_DISMISS);
            }
        });
        findViewById(R.id.bannerNext).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendServiceAction(AlarmForegroundService.ACTION_NEXT_LEG);
            }
        });
        findViewById(R.id.bannerStop).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendServiceAction(AlarmForegroundService.ACTION_STOP);
            }
        });
        // v2.3: 내 열차 탭 컴팩트 상태 바의 미니 버튼
        bannerCompactDismiss.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendServiceAction(AlarmForegroundService.ACTION_DISMISS);
            }
        });
        bannerCompactStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendServiceAction(AlarmForegroundService.ACTION_STOP);
            }
        });
    }

    private void sendServiceAction(String action) {
        try {
            Intent i = new Intent(this, AlarmForegroundService.class).setAction(action);
            startService(i);
        } catch (Exception ignored) {
        }
    }

    private void refreshBanner() {
        if (fullscreenMap) {
            activeBanner.setVisibility(View.GONE);
            return;
        }
        if (AlarmState.running) {
            activeBanner.setVisibility(View.VISIBLE);
            boolean compact = currentTab == 3;
            bannerFull.setVisibility(compact ? View.GONE : View.VISIBLE);
            bannerCompact.setVisibility(compact ? View.VISIBLE : View.GONE);

            String badge;
            int badgeColor;
            if (AlarmState.arrivalActive) {
                // v2.7: 도착역 도착 알림 · 자동 종료 카운트다운
                badge = "🚏 도착 알림";
                badgeColor = color(R.color.danger);
            } else if (AlarmState.alarming) {
                badge = "🔔 알림 발생!";
                badgeColor = color(R.color.danger);
            } else {
                badge = "● 감시 중";
                badgeColor = color(R.color.ok);
            }
            // v2.3: 상태 본문 / ⏱ ETA / 📍 위치 반영을 각각 정확히 1번만 표시 (v2.2 중복 제거)
            String statusBody = StatusFormatter.bannerStatus(AlarmState.status);
            String etaLine = StatusFormatter.etaLine(AlarmState.etaTransfer, AlarmState.etaDest);
            String matchLine = StatusFormatter.matchLine(AlarmState.matchText);
            // v2.7: 도착 알림이 떠 있으면 배너·전체화면 바에 도착 문구와 카운트다운을 우선 표시한다
            boolean arrival = AlarmState.arrivalActive;
            String arrivalTitle = AlarmState.arrivalTitle == null ? "" : AlarmState.arrivalTitle;
            String arrivalDetail = AlarmState.arrivalDetail == null ? "" : AlarmState.arrivalDetail;
            int arrivalSec = AlarmState.arrivalCountdownSec;
            if (arrival) {
                statusBody = arrivalDetail.isEmpty() ? arrivalTitle : arrivalTitle + "\n" + arrivalDetail;
                etaLine = "";
                matchLine = "";
            }
            if (compact) {
                bannerCompactBadge.setText(badge);
                bannerCompactBadge.setTextColor(badgeColor);
                String summary;
                if (arrival) {
                    summary = arrivalTitle;
                    if (arrivalSec >= 0) summary = summary + " · " + StatusFormatter.arrivalCountdownShort(arrivalSec);
                    else if (!arrivalDetail.isEmpty()) summary = summary + " · " + arrivalDetail;
                } else {
                    summary = StatusFormatter.compactSummary(
                            AlarmState.trainPosText, AlarmState.etaTransfer, AlarmState.etaDest);
                    if (summary.isEmpty()) summary = statusBody.replace('\n', ' ').trim();
                }
                if (summary.isEmpty()) summary = "위치를 확인하는 중…";
                bannerCompactText.setText(summary);
            } else {
                bannerBadge.setText(badge);
                bannerBadge.setTextColor(badgeColor);
                bannerTitle.setText(AlarmState.title == null || AlarmState.title.isEmpty() ? "경로" : AlarmState.title);
                bannerStatus.setText(statusBody.isEmpty() ? "위치를 확인하는 중…" : statusBody);
                if (etaLine.isEmpty()) {
                    bannerEta.setVisibility(View.GONE);
                } else {
                    bannerEta.setVisibility(View.VISIBLE);
                    bannerEta.setText(etaLine);
                }
                if (matchLine.isEmpty()) {
                    bannerMatch.setVisibility(View.GONE);
                } else {
                    bannerMatch.setVisibility(View.VISIBLE);
                    bannerMatch.setText(matchLine);
                }
            }
        } else {
            activeBanner.setVisibility(View.GONE);
        }
    }

    private void setupTabs() {
        tabSubway.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(0);
            }
        });
        tabBus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(1);
            }
        });
        tabPlan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(2);
            }
        });
        tabTrain.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(3);
            }
        });
    }

    private void selectTab(int tab) {
        if (wideLayout && tab == 2) tab = 0;
        currentTab = tab;
        if (wideLayout) {
            planPanel.setVisibility(View.VISIBLE);
            tabPlan.setVisibility(View.GONE);
            subwayPanel.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
            busPanel.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
            trainPanel.setVisibility(tab == 3 ? View.VISIBLE : View.GONE);
            tabSubway.setBackgroundResource(tab == 0 ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            tabBus.setBackgroundResource(tab == 1 ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            tabTrain.setBackgroundResource(tab == 3 ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            tabSubway.setTextColor(color(tab == 0 ? R.color.text_primary : R.color.text_secondary));
            tabBus.setTextColor(color(tab == 1 ? R.color.text_primary : R.color.text_secondary));
            tabTrain.setTextColor(color(tab == 3 ? R.color.text_primary : R.color.text_secondary));
        } else {
            subwayPanel.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
            busPanel.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
            planPanel.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);
            trainPanel.setVisibility(tab == 3 ? View.VISIBLE : View.GONE);
            tabSubway.setBackgroundResource(tab == 0 ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            tabBus.setBackgroundResource(tab == 1 ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            tabPlan.setBackgroundResource(tab == 2 ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            tabTrain.setBackgroundResource(tab == 3 ? R.drawable.bg_tab_on : R.drawable.bg_tab_off);
            tabSubway.setTextColor(color(tab == 0 ? R.color.text_primary : R.color.text_secondary));
            tabBus.setTextColor(color(tab == 1 ? R.color.text_primary : R.color.text_secondary));
            tabPlan.setTextColor(color(tab == 2 ? R.color.text_primary : R.color.text_secondary));
            tabTrain.setTextColor(color(tab == 3 ? R.color.text_primary : R.color.text_secondary));
        }
        if (tab == 2) {
            renderPlan();
            scrollPlanToTop();
        }
        if (tab == 0) refreshArrivalIfAny();
        applyTabChrome();
        if (tab == 3) refreshTrainTab();
    }

    /** v2.3: 내 열차 탭에서는 제목 영역을 압축(부제 숨김·제목 축소)하고, 배너를 컴팩트 바로 바꿔 지도 공간을 넓힌다. */
    private void applyTabChrome() {
        if (fullscreenMap) return;
        boolean train = currentTab == 3;
        if (headerTitle != null) {
            float baseSp = getResources().getDimension(R.dimen.header_title)
                    / getResources().getDisplayMetrics().scaledDensity;
            headerTitle.setTextSize(train ? Math.max(17f, baseSp - 5f) : baseSp);
        }
        if (headerSubtitle != null) headerSubtitle.setVisibility(train ? View.GONE : View.VISIBLE);
        refreshBanner();
        if (train) adjustTrainMapHeight();
    }

    /** v2.3: 전체 화면 노선도 — 상단 얇은 반투명 바(위치 요약 + 닫기)만 남기고 화면 전체를 지도로 채운다. */
    private void setFullscreenMap(boolean on) {
        if (fullscreenMap == on) return;
        fullscreenMap = on;
        if (on) {
            headerBar.setVisibility(View.GONE);
            tabBar.setVisibility(View.GONE);
            if (planPaneWrapper != null) planPaneWrapper.setVisibility(View.GONE);
            trainSummaryCard.setVisibility(View.GONE);
            trainChipsScroll.setVisibility(View.GONE);
            trainControlRow.setVisibility(View.GONE);
            fullscreenBar.setVisibility(View.VISIBLE);
            EdgeToEdge.updateBasePadding(mainRoot, 0, 0, 0, 0);
        } else {
            headerBar.setVisibility(View.VISIBLE);
            tabBar.setVisibility(View.VISIBLE);
            if (planPaneWrapper != null) planPaneWrapper.setVisibility(View.VISIBLE);
            trainSummaryCard.setVisibility(View.VISIBLE);
            trainChipsScroll.setVisibility(View.VISIBLE);
            trainControlRow.setVisibility(View.VISIBLE);
            fullscreenBar.setVisibility(View.GONE);
            int pad = getResources().getDimensionPixelSize(
                    wideLayout ? R.dimen.screen_pad_h : R.dimen.screen_pad);
            EdgeToEdge.updateBasePadding(mainRoot, pad, 0, pad, 0);
        }
        applyTabChrome();
        refreshBanner();
        updateFullscreenBar();
        adjustTrainMapHeight();
        metroMap.post(new Runnable() {
            @Override
            public void run() {
                metroMap.focusOnMyTrain();
            }
        });
    }

    private void updateFullscreenBar() {
        if (fullscreenBarText == null) return;
        String text;
        if (AlarmState.running) {
            String sum;
            if (AlarmState.arrivalActive) {
                // v2.7: 도착역 도착 알림 · 자동 종료 카운트다운
                String at = AlarmState.arrivalTitle == null ? "" : AlarmState.arrivalTitle;
                int sec = AlarmState.arrivalCountdownSec;
                String ad = AlarmState.arrivalDetail == null ? "" : AlarmState.arrivalDetail;
                sum = at;
                if (sec >= 0) sum = sum + " · " + StatusFormatter.arrivalCountdownShort(sec);
                else if (!ad.isEmpty()) sum = sum + " · " + ad;
                sum = "🚏 " + sum;
            } else {
                sum = StatusFormatter.compactSummary(
                        AlarmState.trainPosText, AlarmState.etaTransfer, AlarmState.etaDest);
                if (sum.isEmpty()) sum = "내 열차 위치를 확인하는 중…";
                if (AlarmState.alarming) sum = "🔔 " + sum;
            }
            text = sum;
        } else {
            text = "🗺 수도권 노선도 · 핀치로 확대, 드래그로 이동";
        }
        fullscreenBarText.setText(text);
    }

    @Override
    public void onBackPressed() {
        if (fullscreenMap) {
            setFullscreenMap(false);
            return;
        }
        super.onBackPressed();
    }

    // ================= 지하철 =================

    private void setupSubway() {
        findViewById(R.id.subwayFromRow).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openStationPicker(true);
            }
        });
        findViewById(R.id.subwayToRow).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openStationPicker(false);
            }
        });
        findViewById(R.id.subwaySearchBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSubwaySearch();
            }
        });
        subwayStartBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pendingLegs == null || pendingLegs.isEmpty()) return;
                RoutePlan p = new RoutePlan("", pendingLegs);
                startAlarm(p);
            }
        });
        subwayAddBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pendingLegs == null || pendingLegs.isEmpty()) return;
                for (RouteLeg l : pendingLegs) draft.legs.add(l);
                RouteStore.saveDraft(MainActivity.this, draft);
                renderPlan();
                Toast.makeText(MainActivity.this, "지하철 구간 " + pendingLegs.size() + "개를 내 경로에 추가했습니다", Toast.LENGTH_SHORT).show();
                selectTab(2);
            }
        });
        findViewById(R.id.subwayArrivalRefresh).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!arrivalStationName.isEmpty()) loadStationArrival(arrivalStationName);
            }
        });
    }

    private ArrayAdapter<String> makeTextAdapter(List<String> data) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, data) {
            @NonNull
            @Override
            public View getView(int position, View convertView, @NonNull ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(color(R.color.text_primary));
                tv.setTextSize(15f);
                tv.setPadding(dp(6), dp(12), dp(6), dp(12));
                return tv;
            }
        };
    }

    private void styleEditText(EditText et, String hint) {
        et.setBackgroundResource(R.drawable.bg_input);
        et.setHint(hint);
        et.setTextColor(color(R.color.text_primary));
        et.setHintTextColor(color(R.color.hint));
        et.setTextSize(15f);
        et.setPadding(dp(14), dp(12), dp(14), dp(12));
    }

    private void openStationPicker(final boolean isFrom) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        final EditText input = new EditText(this);
        styleEditText(input, "역 이름 검색 (예: 병점, 서울, 구로)");
        input.setSingleLine(true);
        box.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final ListView list = new ListView(this);
        final List<SubwayRepository.StationInfo> current = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        final ArrayAdapter<String> adapter = makeTextAdapter(labels);
        list.setAdapter(adapter);
        list.setDivider(null);
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340)));

        final Runnable refresh = new Runnable() {
            @Override
            public void run() {
                current.clear();
                labels.clear();
                String q = input.getText().toString();
                if (q.trim().isEmpty()) current.addAll(repo.popularStations());
                else current.addAll(repo.search(q));
                int limit = Math.min(current.size(), 80);
                for (int i = 0; i < limit; i++) {
                    SubwayRepository.StationInfo s = current.get(i);
                    labels.add(s.name + "  ·  " + s.linesDisplay);
                }
                if (labels.isEmpty()) labels.add("검색 결과가 없습니다");
                adapter.notifyDataSetChanged();
            }
        };
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refresh.run();
            }
        });

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(isFrom ? "출발역 선택" : "도착역 선택")
                .setView(box)
                .setNegativeButton("닫기", null)
                .create();

        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position >= current.size()) return;
                SubwayRepository.StationInfo si = current.get(position);
                if (isFrom) {
                    subwayFrom = si.name;
                    subwayFromValue.setText(si.name + " · " + si.linesDisplay);
                } else {
                    subwayTo = si.name;
                    subwayToValue.setText(si.name + " · " + si.linesDisplay);
                }
                pendingLegs = null;
                subwayResultBox.setVisibility(View.GONE);
                subwayStartBtn.setVisibility(View.GONE);
                subwayAddBtn.setVisibility(View.GONE);
                subwaySearchStatus.setVisibility(View.GONE);
                dialog.dismiss();
                // v2.2: 역을 선택하면 실시간 도착정보(곧 도착/몇 분 후)를 바로 보여 준다
                loadStationArrival(si.name);
            }
        });
        dialog.show();
        refresh.run();
    }

    private void doSubwaySearch() {
        if (subwayFrom == null || subwayTo == null) {
            Toast.makeText(this, "출발역과 도착역을 모두 선택하세요", Toast.LENGTH_SHORT).show();
            return;
        }
        if (subwayFrom.equals(subwayTo)) {
            Toast.makeText(this, "출발역과 도착역이 같습니다", Toast.LENGTH_SHORT).show();
            return;
        }
        List<RouteLeg> legs = repo.findRoute(subwayFrom, subwayTo);
        if (legs == null || legs.isEmpty()) {
            pendingLegs = null;
            subwayResultBox.setVisibility(View.GONE);
            subwayStartBtn.setVisibility(View.GONE);
            subwayAddBtn.setVisibility(View.GONE);
            subwaySearchStatus.setVisibility(View.VISIBLE);
            subwaySearchStatus.setText("경로를 찾을 수 없습니다. 다른 역을 선택해 보세요.");
            return;
        }
        pendingLegs = legs;
        renderRoutePreview(legs);
    }

    private int parseColor(String hex, int fallback) {
        try {
            return Color.parseColor(hex);
        } catch (Exception e) {
            return fallback;
        }
    }

    private View colorBar(String hex) {
        View bar = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setColor(parseColor(hex, 0xFF5B8DEF));
        g.setCornerRadius(dp(4));
        bar.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(6), ViewGroup.LayoutParams.MATCH_PARENT);
        bar.setLayoutParams(lp);
        return bar;
    }

    private void renderRoutePreview(List<RouteLeg> legs) {
        subwayResultBox.removeAllViews();
        subwayResultBox.setVisibility(View.VISIBLE);
        subwayStartBtn.setVisibility(View.VISIBLE);
        subwayAddBtn.setVisibility(View.VISIBLE);
        subwaySearchStatus.setVisibility(View.GONE);

        int totalStops = 0;
        for (RouteLeg l : legs) totalStops += l.stopsBetween();
        int transfers = Math.max(0, legs.size() - 1);
        int minutes = totalStops * 2 + transfers * 4;

        TextView summary = new TextView(this);
        summary.setText("총 " + totalStops + "개 역 · 환승 " + transfers + "회 · 예상 약 " + minutes + "분");
        summary.setTextColor(color(R.color.accent2));
        summary.setTextSize(14f);
        summary.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = dp(8);
        subwayResultBox.addView(summary, slp);

        for (int i = 0; i < legs.size(); i++) {
            RouteLeg leg = legs.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBackgroundResource(R.drawable.bg_row);
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);

            row.addView(colorBar(leg.lineColor));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(10);
            texts.setLayoutParams(tlp);

            TextView t1 = new TextView(this);
            t1.setText(leg.lineLabel() + "  " + leg.fromName + " → " + leg.toName);
            t1.setTextColor(color(R.color.text_primary));
            t1.setTextSize(15f);
            t1.setTypeface(null, android.graphics.Typeface.BOLD);
            texts.addView(t1);

            int expressCount = 0;
            for (StopPoint sp : leg.stops) if (sp.express) expressCount++;
            String sub = leg.stopsBetween() + "개 역 · " + leg.dir;
            if (expressCount > 0 && expressCount < leg.stops.size()) {
                sub += " · 급행 정차역 " + expressCount + "개";
            }
            TextView t2 = new TextView(this);
            t2.setText(sub);
            t2.setTextColor(color(R.color.text_secondary));
            t2.setTextSize(13f);
            t2.setPadding(0, dp(2), 0, 0);
            texts.addView(t2);

            if (i < legs.size() - 1) {
                TextView t3 = new TextView(this);
                t3.setText("↳ " + leg.toName + "역에서 " + legs.get(i + 1).lineLabel() + "으로 환승");
                t3.setTextColor(color(R.color.accent2));
                t3.setTextSize(13f);
                t3.setPadding(0, dp(4), 0, 0);
                texts.addView(t3);
            }
            row.addView(texts);
            subwayResultBox.addView(row);
        }
    }

    // ================= 알림 시작 / 배너 =================

    private void startAlarm(RoutePlan plan) {
        if (plan == null || plan.legs.isEmpty()) {
            Toast.makeText(this, "먼저 경로를 구성하세요", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!hasLocationPermission()) {
            Toast.makeText(this, "위치 권한을 허용한 뒤 다시 시작해 주세요", Toast.LENGTH_LONG).show();
            requestPermissionsIfNeeded();
            return;
        }
        try {
            Intent i = new Intent(this, AlarmForegroundService.class);
            i.setAction(AlarmForegroundService.ACTION_START);
            i.putExtra(AlarmForegroundService.EXTRA_PLAN, plan.toJsonString());
            ContextCompat.startForegroundService(this, i);
            Toast.makeText(this, "알림 감시를 시작합니다. 이어폰을 연결해 주세요!", Toast.LENGTH_SHORT).show();
            if (!wideLayout) selectTab(2);
            refreshBanner();
        } catch (Exception e) {
            Toast.makeText(this, "알림 시작 실패: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // ================= 버스 =================

    private void setupBus() {
        findViewById(R.id.busSearchStopBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ensureSeedStops();
                openBusStopPicker(false);
            }
        });
        findViewById(R.id.busNearbyBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showNearbyStops();
            }
        });
        findViewById(R.id.busManualBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showManualStopDialog(false);
            }
        });
        // v2.3: 지도에서 버스 정류장 찾기 (WebView + OpenStreetMap 타일, 유료 키 불필요)
        findViewById(R.id.busMapBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openBusMap();
            }
        });
        renderBusNotice();
    }

    private void openBusMap() {
        Intent i = new Intent(this, BusMapActivity.class);
        if (hasLocationPermission()) {
            Location l = getLastLocation();
            if (l != null) {
                i.putExtra(BusMapActivity.EXTRA_MY_LAT, l.getLatitude());
                i.putExtra(BusMapActivity.EXTRA_MY_LNG, l.getLongitude());
            }
        }
        startActivityForResult(i, REQ_BUS_MAP);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_BUS_MAP || resultCode != Activity.RESULT_OK || data == null) return;
        String name = data.getStringExtra(BusMapActivity.EXTRA_NAME);
        if (name == null || name.trim().isEmpty()) return;
        BusStop s = new BusStop(
                data.getStringExtra(BusMapActivity.EXTRA_STATION_ID),
                name,
                data.getStringExtra(BusMapActivity.EXTRA_MOBILE_NO),
                data.getStringExtra(BusMapActivity.EXTRA_REGION),
                data.getDoubleExtra(BusMapActivity.EXTRA_LAT, 0.0),
                data.getDoubleExtra(BusMapActivity.EXTRA_LNG, 0.0),
                data.getStringExtra(BusMapActivity.EXTRA_SOURCE));
        String role = data.getStringExtra(BusMapActivity.EXTRA_ROLE);
        if (BusMapActivity.ROLE_ALIGHT.equals(role)) {
            onAlightStopChosen(s);
        } else {
            onBusStopChosen(s);
        }
    }

    private void renderBusNotice() {
        if (busKeyNotice == null) return;
        if (prefs.getDataKey().isEmpty()) {
            busKeyNotice.setVisibility(View.VISIBLE);
            busKeyNotice.setText("현재 공공데이터포털 키가 없어 '기본 정류장 목록 + GPS 반경' 모드로 동작합니다. 키를 넣으면 경유 노선·실시간 버스 위치까지 확인합니다. (설정 → 공공데이터포털 인증키)");
        } else {
            busKeyNotice.setVisibility(View.VISIBLE);
            busKeyNotice.setTextColor(color(R.color.accent2));
            busKeyNotice.setText("✅ 공공데이터포털 키 연결됨 · 정류장 검색, 경유 노선, 실시간 버스 위치를 불러옵니다.");
        }
    }

    private void ensureSeedStops() {
        if (seedStops != null) return;
        seedStops = BusStopSeed.load(this);
    }

    private List<BusStop> filterSeed(String q) {
        ensureSeedStops();
        List<BusStop> out = new ArrayList<>();
        String query = q == null ? "" : q.trim().replace(" ", "");
        for (BusStop s : seedStops) {
            if (query.isEmpty() || s.name.replace(" ", "").contains(query) || s.mobileNo.contains(query)) out.add(s);
        }
        return out;
    }

    private List<BusStop> allSearchableStops(String q) {
        List<BusStop> out = new ArrayList<>();
        String query = q == null ? "" : q.trim().replace(" ", "");
        for (BusStop s : RouteStore.loadCustomStops(this)) {
            if (query.isEmpty() || s.name.replace(" ", "").contains(query) || s.stationId.contains(query) || s.mobileNo.contains(query)) out.add(s);
        }
        out.addAll(filterSeed(q));
        return out;
    }

    private static class StopAdapter extends BaseAdapter {
        private final Context ctx;
        private final List<BusStop> items;

        StopAdapter(Context ctx, List<BusStop> items) {
            this.ctx = ctx;
            this.items = items;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout box;
            TextView t1;
            TextView t2;
            if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getChildCount() == 2) {
                box = (LinearLayout) convertView;
                t1 = (TextView) box.getChildAt(0);
                t2 = (TextView) box.getChildAt(1);
            } else {
                box = new LinearLayout(ctx);
                box.setOrientation(LinearLayout.VERTICAL);
                int pad = Math.round(12 * ctx.getResources().getDisplayMetrics().density);
                box.setPadding(pad / 2, pad, pad / 2, pad);
                t1 = new TextView(ctx);
                t1.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary));
                t1.setTextSize(15f);
                t1.setTypeface(null, android.graphics.Typeface.BOLD);
                t2 = new TextView(ctx);
                t2.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary));
                t2.setTextSize(12f);
                box.addView(t1);
                box.addView(t2);
            }
            BusStop s = items.get(position);
            t1.setText(s.name);
            t2.setText(s.subtitle());
            return box;
        }
    }

    private void showStopListDialog(String title, List<BusStop> stops, final boolean forAlight) {
        final List<BusStop> data = new ArrayList<>(stops);
        StopAdapter adapter = new StopAdapter(this, data);
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(title);
        b.setAdapter(adapter, new android.content.DialogInterface.OnClickListener() {
            @Override
            public void onClick(android.content.DialogInterface dialog, int which) {
                if (which < 0 || which >= data.size()) return;
                BusStop s = data.get(which);
                dialog.dismiss();
                if (forAlight) onAlightStopChosen(s);
                else onBusStopChosen(s);
            }
        });
        b.setNeutralButton("직접 등록", new android.content.DialogInterface.OnClickListener() {
            @Override
            public void onClick(android.content.DialogInterface dialog, int which) {
                showManualStopDialog(forAlight);
            }
        });
        b.setNegativeButton("닫기", null);
        b.show();
    }

    private void openBusStopPicker(final boolean forAlight) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        final EditText input = new EditText(this);
        styleEditText(input, "정류장 이름 또는 번호 (예: 병점역후문)");
        input.setSingleLine(true);
        box.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView status = new TextView(this);
        status.setTextColor(color(R.color.text_secondary));
        status.setTextSize(12f);
        status.setPadding(dp(4), dp(6), dp(4), dp(6));
        box.addView(status);

        final ListView list = new ListView(this);
        final List<BusStop> current = new ArrayList<>();
        final StopAdapter adapter = new StopAdapter(this, current);
        list.setAdapter(adapter);
        list.setDivider(null);
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(330)));

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(forAlight ? "하차 정류장 선택" : "승차 정류장 검색")
                .setView(box)
                .setNeutralButton("직접 등록", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        showManualStopDialog(forAlight);
                    }
                })
                .setNegativeButton("닫기", null)
                .create();

        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable doSearch = new Runnable() {
            @Override
            public void run() {
                final String q = input.getText().toString().trim();
                final String key = prefs.getDataKey();
                final int seq = ++stopSearchSeq;
                if (q.isEmpty() || key.isEmpty() || !hasDataKey()) {
                    current.clear();
                    current.addAll(allSearchableStops(q));
                    adapter.notifyDataSetChanged();
                    status.setText(key.isEmpty() ? "기본·직접 등록 정류장 " + current.size() + "개 (API 키 없음)" : "검색 중…");
                    return;
                }
                final List<BusStop> base = allSearchableStops(q);
                final List<BusStop> gbisList = new ArrayList<>();
                final List<BusStop> seoulList = new ArrayList<>();
                final boolean[] done = new boolean[]{false, false};
                final int[] counts = new int[]{0, 0};
                final String[] errs = new String[]{null, null};
                final Runnable refresh = new Runnable() {
                    @Override
                    public void run() {
                        if (seq != stopSearchSeq) return;
                        if (!dialog.isShowing() || isFinishing() || isDestroyed()) return;
                        if (!q.equals(input.getText().toString().trim())) return;
                        current.clear();
                        Set<String> seen = new HashSet<>();
                        for (int s = 0; s < 2; s++) {
                            List<BusStop> src = s == 0 ? gbisList : seoulList;
                            for (BusStop b : src) {
                                if (b == null) continue;
                                if (seen.add(stopDedupeKey(b))) current.add(b);
                            }
                        }
                        for (BusStop b : base) {
                            if (seen.add(stopDedupeKey(b))) current.add(b);
                        }
                        adapter.notifyDataSetChanged();
                        status.setText(BusSearchStatus.build(done[0], counts[0], errs[0],
                                done[1], counts[1], errs[1], base.size()));
                    }
                };
                current.clear();
                current.addAll(base);
                adapter.notifyDataSetChanged();
                status.setText(BusSearchStatus.build(false, 0, null, false, 0, null, base.size()));
                // v2.5: 경기 GBIS와 서울 버스를 병렬로 호출 — 서울 API가 타임아웃/실패해도 경기 결과를 먼저 즉시 보여 준다.
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final List<BusStop> live = new ArrayList<>();
                        String err = null;
                        try {
                            live.addAll(BusApi.searchGbisStations(key, q));
                        } catch (Exception e) {
                            err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                        }
                        final String ferr = err;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (seq != stopSearchSeq) return;
                                gbisList.clear();
                                gbisList.addAll(live);
                                counts[0] = live.size();
                                errs[0] = ferr;
                                done[0] = true;
                                refresh.run();
                            }
                        });
                    }
                }).start();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final List<BusStop> live = new ArrayList<>();
                        String err = null;
                        try {
                            live.addAll(BusApi.searchSeoulStations(key, q));
                        } catch (Exception e) {
                            err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                        }
                        final String ferr = err;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (seq != stopSearchSeq) return;
                                seoulList.clear();
                                seoulList.addAll(live);
                                counts[1] = live.size();
                                errs[1] = ferr;
                                done[1] = true;
                                refresh.run();
                            }
                        });
                    }
                }).start();
            }
        };

        final Runnable debounce = new Runnable() {
            @Override
            public void run() {
                doSearch.run();
            }
        };
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                h.removeCallbacks(debounce);
                if (s.toString().trim().isEmpty()) {
                    doSearch.run();
                } else {
                    h.postDelayed(debounce, 600L);
                }
            }
        });

        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= current.size()) return;
                BusStop s = current.get(position);
                dialog.dismiss();
                if (forAlight) onAlightStopChosen(s);
                else onBusStopChosen(s);
            }
        });

        dialog.show();
        current.addAll(allSearchableStops(""));
        adapter.notifyDataSetChanged();
        status.setText(prefs.getDataKey().isEmpty()
                ? "기본·직접 등록 정류장 " + current.size() + "개 (API 키를 넣으면 온라인 검색)"
                : "기본 목록 " + current.size() + "개 · 검색어를 입력하면 경기도·서울 정류장을 찾습니다");
    }

    private boolean hasDataKey() {
        return !prefs.getDataKey().isEmpty();
    }

    private void showNearbyStops() {
        if (!hasDataKey()) {
            Toast.makeText(this, "내 주변 정류장 자동 탐색은 공공데이터포털 키가 필요합니다. 설정에서 키를 넣어 주세요.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!hasLocationPermission()) {
            requestPermissionsIfNeeded();
            Toast.makeText(this, "위치 권한이 필요합니다", Toast.LENGTH_SHORT).show();
            return;
        }
        Location l = getLastLocation();
        if (l == null) {
            Toast.makeText(this, "현재 위치를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        final double lat = l.getLatitude();
        final double lng = l.getLongitude();
        busStatus.setText("내 주변 정류장을 찾는 중…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<BusStop> list = null;
                String err = null;
                try {
                    list = BusApi.getGbisAround(prefs.getDataKey(), lat, lng);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final List<BusStop> flist = list;
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (flist == null || flist.isEmpty()) {
                            busStatus.setText("주변 정류장을 찾지 못했습니다." + (ferr == null ? "" : " (" + ferr + ")"));
                            showStopListDialog("주변 정류장 없음 · 직접 선택", allSearchableStops(""), false);
                            return;
                        }
                        busStatus.setText("주변 정류장 " + flist.size() + "개를 찾았습니다.");
                        showStopListDialog("내 주변 정류장 (반경 500m)", flist, false);
                    }
                });
            }
        }).start();
    }

    private void showManualStopDialog(final boolean forAlight) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        final EditText nameEt = new EditText(this);
        styleEditText(nameEt, "정류장 이름 (예: 병점역후문)");
        box.addView(nameEt, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final EditText idEt = new EditText(this);
        styleEditText(idEt, "정류장 ID / ARS 번호 (선택)");
        LinearLayout.LayoutParams idlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        idlp.topMargin = dp(8);
        box.addView(idEt, idlp);

        Location l = getLastLocation();
        double lat = l != null ? l.getLatitude() : 0.0;
        double lng = l != null ? l.getLongitude() : 0.0;

        final EditText latEt = new EditText(this);
        styleEditText(latEt, "위도 (예: 37.2065)");
        latEt.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        if (lat != 0.0) latEt.setText(String.format("%.6f", lat));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(8);
        box.addView(latEt, llp);

        final EditText lngEt = new EditText(this);
        styleEditText(lngEt, "경도 (예: 127.0330)");
        lngEt.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        if (lng != 0.0) lngEt.setText(String.format("%.6f", lng));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(8);
        box.addView(lngEt, glp);

        TextView note = new TextView(this);
        note.setText("위도·경도는 현재 위치로 자동 입력됩니다. 정류장 위치에 맞게 수정해도 됩니다. 이 정류장은 GPS 반경(설정의 버스 반경) 안에 들어오면 하차 알림을 보냅니다.");
        note.setTextColor(color(R.color.text_secondary));
        note.setTextSize(12f);
        note.setPadding(0, dp(8), 0, 0);
        box.addView(note);

        new AlertDialog.Builder(this)
                .setTitle("정류장 직접 등록")
                .setView(box)
                .setPositiveButton("저장", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        String name = nameEt.getText().toString().trim();
                        double la = parseDouble(latEt.getText().toString());
                        double ln = parseDouble(lngEt.getText().toString());
                        if (name.isEmpty() || la == 0.0 || ln == 0.0) {
                            Toast.makeText(MainActivity.this, "이름·위도·경도를 확인하세요 (위치 권한을 허용하면 자동 입력됩니다)", Toast.LENGTH_LONG).show();
                            return;
                        }
                        BusStop s = new BusStop("", name, idEt.getText().toString().trim(), "직접 등록", la, ln, "MANUAL");
                        RouteStore.addCustomStop(MainActivity.this, s);
                        if (forAlight) onAlightStopChosen(s);
                        else onBusStopChosen(s);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private static double parseDouble(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private void onBusStopChosen(BusStop stop) {
        if (stop.source == null || stop.source.isEmpty()) stop.source = "SEED";
        busStatus.setText("승차 정류장: " + stop.name + " (" + stop.subtitle() + ")");
        if (prefs.getDataKey().isEmpty() || stop.stationId.isEmpty()) {
            // GPS 반경 전용 플로우 (또는 서울 노선번호 검색: 키가 있으면 노선번호 검색 선택지 제공)
            if (!prefs.getDataKey().isEmpty() && "SEOUL".equals(stop.source)) {
                showSeoulRouteFlow(stop);
            } else if (!prefs.getDataKey().isEmpty() && "GBIS".equals(stop.source)) {
                showGbisArrivalsFlow(stop);
            } else if (!prefs.getDataKey().isEmpty()) {
                askBusFlowMode(stop);
            } else {
                beginGpsOnlyFlow(stop);
            }
            return;
        }
        if ("GBIS".equals(stop.source)) showGbisArrivalsFlow(stop);
        else if ("SEOUL".equals(stop.source)) showSeoulRouteFlow(stop);
        else beginGpsOnlyFlow(stop);
    }

    private void askBusFlowMode(final BusStop stop) {
        new AlertDialog.Builder(this)
                .setTitle(stop.name + " · 버스 구간 만들기")
                .setMessage("이 정류장은 기본/직접 등록 정류장입니다.\n· 공공데이터포털 키가 있으므로 온라인에서 경유 노선을 찾아볼 수 있습니다.\n· 또는 하차 정류장 좌표만 지정해 GPS 반경으로 알림을 받을 수 있습니다.")
                .setPositiveButton("노선번호로 찾기", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        showSeoulRouteFlow(stop);
                    }
                })
                .setNeutralButton("GPS 반경 전용", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        beginGpsOnlyFlow(stop);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void beginGpsOnlyFlow(BusStop boardStop) {
        pendingBoardStop = boardStop;
        busStatus.setText("승차: " + boardStop.name + " · 하차 정류장을 선택하세요 (GPS 반경으로 알림)");
        openBusStopPicker(true);
    }

    private void onAlightStopChosen(BusStop alight) {
        if (pendingBoardStop == null) {
            Toast.makeText(this, "먼저 승차 정류장을 선택하세요", Toast.LENGTH_SHORT).show();
            return;
        }
        if (alight.name.equals(pendingBoardStop.name) && Math.abs(alight.lat - pendingBoardStop.lat) < 1e-5) {
            Toast.makeText(this, "승차·하차 정류장이 같습니다", Toast.LENGTH_SHORT).show();
            return;
        }
        showGpsOnlyRouteNameDialog(pendingBoardStop, alight);
    }

    private void showGpsOnlyRouteNameDialog(final BusStop board, final BusStop alight) {
        final EditText et = new EditText(this);
        styleEditText(et, "노선번호 (선택 · 예: 1000)");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        box.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("버스 구간 추가 (GPS 반경)")
                .setMessage(board.name + " → " + alight.name + "\n\nGPS 반경 " + prefs.getBusRadius() + "m 안에 하차 정류장이 들어오면 알림을 보냅니다. (설정에서 변경)")
                .setView(box)
                .setPositiveButton("구간 추가", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        String rn = et.getText().toString().trim();
                        if (rn.isEmpty()) rn = "버스";
                        RouteLeg leg = new RouteLeg();
                        leg.type = RouteLeg.TYPE_BUS;
                        leg.lineName = rn;
                        leg.routeName = rn;
                        leg.routeSource = "MANUAL";
                        leg.lineColor = "#43A047";
                        leg.fromName = board.name;
                        leg.fromLat = board.lat;
                        leg.fromLng = board.lng;
                        leg.fromId = board.stationId;
                        leg.toName = alight.name;
                        leg.toLat = alight.lat;
                        leg.toLng = alight.lng;
                        leg.toId = alight.stationId;
                        leg.dir = "GPS 반경 " + prefs.getBusRadius() + "m";
                        leg.stops.add(new StopPoint(board.name, board.lat, board.lng, board.stationId));
                        leg.stops.add(new StopPoint(alight.name, alight.lat, alight.lng, alight.stationId));
                        appendLeg(leg);
                        pendingBoardStop = null;
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private String busColorForType(int routeTypeCd) {
        // 11/14/16/17/51 등 광역·직행 계열 빨강, 12/13/21/22/23 시내 계열 초록, 30 마을 파랑
        if (routeTypeCd == 30) return "#4A90D9";
        if (routeTypeCd == 11 || routeTypeCd == 14 || routeTypeCd == 16 || routeTypeCd == 17 || routeTypeCd >= 41) return "#E53935";
        if (routeTypeCd == 12 || routeTypeCd == 13 || routeTypeCd == 15 || routeTypeCd == 21 || routeTypeCd == 22 || routeTypeCd == 23) return "#43A047";
        return "#5E7BFF";
    }

    private String busColorForSeoulRoute(String routeType) {
        // 3 간선(파랑), 4 지선(초록), 6 광역(빨강), 2 마을(초록)
        if ("3".equals(routeType)) return "#3D6FE0";
        if ("6".equals(routeType)) return "#E53935";
        if ("4".equals(routeType) || "2".equals(routeType)) return "#43A047";
        return "#5E7BFF";
    }

    private void appendLeg(RouteLeg leg) {
        draft.legs.add(leg);
        RouteStore.saveDraft(this, draft);
        renderPlan();
        Toast.makeText(this, leg.lineLabel() + " 구간을 내 경로에 추가했습니다", Toast.LENGTH_SHORT).show();
        busStatus.setText("추가됨: " + leg.lineLabel() + " " + leg.fromName + " → " + leg.toName + " · '내 경로'에서 확인하고 알림을 시작하세요.");
        if (wideLayout) {
            // 내 경로 패널이 항상 보이므로 탭 유지
        } else {
            selectTab(2);
        }
    }

    // ---------- GBIS (경기도) ----------

    private void showGbisArrivalsFlow(final BusStop stop) {
        busStatus.setText(stop.name + " 경유 노선 도착정보를 불러오는 중…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<BusApi.BusArrival> arr = null;
                String err = null;
                try {
                    arr = BusApi.getGbisArrivals(prefs.getDataKey(), stop.stationId);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final List<BusApi.BusArrival> farr = arr;
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (farr == null || farr.isEmpty()) {
                            busStatus.setText("경유 노선 도착정보가 없습니다." + (ferr == null ? "" : " (" + ferr + ")"));
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("경유 노선을 불러오지 못했습니다")
                                    .setMessage("· 노선번호로 직접 노선을 검색해 볼까요?\n· 아니면 GPS 반경 전용으로 하차 정류장만 지정할 수 있습니다.")
                                    .setPositiveButton("노선번호로 검색", new android.content.DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(android.content.DialogInterface dialog, int which) {
                                            showSeoulRouteFlow(stop);
                                        }
                                    })
                                    .setNeutralButton("GPS 전용으로 진행", new android.content.DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(android.content.DialogInterface dialog, int which) {
                                            beginGpsOnlyFlow(stop);
                                        }
                                    })
                                    .setNegativeButton("취소", null)
                                    .show();
                            return;
                        }
                        busStatus.setText(stop.name + " · 경유 노선 " + farr.size() + "개");
                        List<String> labels = new ArrayList<>();
                        for (BusApi.BusArrival a : farr) labels.add(a.describe());
                        AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this);
                        b.setTitle(stop.name + " · 노선 선택");
                        b.setAdapter(makeTextAdapter(labels), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                if (which < 0 || which >= farr.size()) return;
                                dialog.dismiss();
                                showGbisRouteFlow(stop, farr.get(which));
                            }
                        });
                        b.setNeutralButton("노선번호 직접 입력", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                showSeoulRouteFlow(stop);
                            }
                        });
                        b.setNegativeButton("취소", null);
                        b.show();
                    }
                });
            }
        }).start();
    }

    private void showGbisRouteFlow(final BusStop boardStop, final BusApi.BusArrival arrival) {
        busStatus.setText(arrival.routeName + "번 노선의 정류장 순서를 불러오는 중…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<BusApi.RouteStation> rs = null;
                String err = null;
                try {
                    rs = BusApi.getGbisRouteStations(prefs.getDataKey(), arrival.routeId);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final List<BusApi.RouteStation> frs = rs;
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (frs == null || frs.isEmpty()) {
                            busStatus.setText("노선 정류장 정보를 불러오지 못했습니다." + (ferr == null ? "" : " (" + ferr + ")"));
                            Toast.makeText(MainActivity.this, "노선 정류장을 불러오지 못했습니다", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Collections.sort(frs, new Comparator<BusApi.RouteStation>() {
                            @Override
                            public int compare(BusApi.RouteStation a, BusApi.RouteStation b) {
                                return Integer.compare(a.stationSeq, b.stationSeq);
                            }
                        });
                        int boardSeq = arrival.staOrder;
                        if (boardSeq <= 0) {
                            for (BusApi.RouteStation r : frs) {
                                if (r.stationId.equals(boardStop.stationId)) {
                                    boardSeq = r.stationSeq;
                                    break;
                                }
                            }
                        }
                        final int fBoardSeq = boardSeq;
                        final List<BusApi.RouteStation> after = new ArrayList<>();
                        for (BusApi.RouteStation r : frs) {
                            if (r.stationSeq > fBoardSeq) after.add(r);
                        }
                        if (after.isEmpty()) {
                            Toast.makeText(MainActivity.this, "하차 정류장 후보를 찾지 못했습니다 (회차 방향일 수 있습니다)", Toast.LENGTH_LONG).show();
                            return;
                        }
                        List<String> labels = new ArrayList<>();
                        for (BusApi.RouteStation r : after) labels.add(r.stationName + "  (" + r.stationSeq + "번째 정류장)");
                        AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this);
                        b.setTitle(arrival.routeName + "번 · 하차 정류장 선택 (" + after.size() + "개)");
                        b.setAdapter(makeTextAdapter(labels), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                if (which < 0 || which >= after.size()) return;
                                dialog.dismiss();
                                BusApi.RouteStation alight = after.get(which);
                                buildGbisLeg(boardStop, arrival, frs, fBoardSeq, alight);
                            }
                        });
                        b.setNegativeButton("취소", null);
                        b.show();
                    }
                });
            }
        }).start();
    }

    private void buildGbisLeg(BusStop boardStop, BusApi.BusArrival arrival, List<BusApi.RouteStation> all,
                              int boardSeq, BusApi.RouteStation alight) {
        RouteLeg leg = new RouteLeg();
        leg.type = RouteLeg.TYPE_BUS;
        leg.lineName = arrival.routeName;
        leg.routeName = arrival.routeName;
        leg.routeId = arrival.routeId;
        leg.routeSource = "GBIS";
        leg.lineColor = busColorForType(arrival.routeTypeCd);
        leg.fromName = boardStop.name;
        leg.fromLat = boardStop.lat;
        leg.fromLng = boardStop.lng;
        leg.fromId = boardStop.stationId;
        leg.boardOrder = boardSeq;
        leg.toName = alight.stationName;
        leg.toLat = alight.lat;
        leg.toLng = alight.lng;
        leg.toId = alight.stationId;
        leg.staOrder = alight.stationSeq;
        leg.dir = arrival.routeDestName == null || arrival.routeDestName.isEmpty() ? "노선 진행 방향" : arrival.routeDestName + " 방면";

        // 승차 정류장 포함 ~ 하차 정류장까지 순서대로
        boolean hasBoard = false;
        for (BusApi.RouteStation r : all) {
            if (r.stationSeq < boardSeq) continue;
            if (r.stationSeq > alight.stationSeq) break;
            StopPoint sp = new StopPoint(r.stationName, r.lat, r.lng, r.stationId);
            if (r.stationSeq == boardSeq) {
                sp.name = boardStop.name;
                sp.lat = boardStop.lat;
                sp.lng = boardStop.lng;
                hasBoard = true;
            }
            leg.stops.add(sp);
        }
        if (!hasBoard) {
            leg.stops.add(0, new StopPoint(boardStop.name, boardStop.lat, boardStop.lng, boardStop.stationId));
        }
        if (leg.stops.size() < 2) {
            Toast.makeText(this, "구간 정류장이 부족합니다", Toast.LENGTH_SHORT).show();
            return;
        }
        appendLeg(leg);
    }

    // ---------- 서울 버스 (노선번호 검색 → 경유 정류소) ----------

    private void showSeoulRouteFlow(final BusStop boardStop) {
        final EditText et = new EditText(this);
        styleEditText(et, "노선번호 (예: 1000, 7900, 360)");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        box.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("노선번호로 버스 경유 정류소 찾기")
                .setMessage("승차 정류장: " + boardStop.name + "\n경기도 GBIS·서울시 버스에서 노선을 찾아 경유 정류소 중 하차 정류장을 선택합니다.")
                .setView(box)
                .setPositiveButton("검색", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        String q = et.getText().toString().trim();
                        if (q.isEmpty()) return;
                        searchSeoulRoutesAndPick(boardStop, q);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private static String stopDedupeKey(BusStop s) {
        if (s == null) return "";
        if (s.stationId != null && !s.stationId.isEmpty()) return s.source + ":" + s.stationId;
        return (s.name == null ? "" : s.name) + "@" + Math.round(s.lat * 1e5) + "," + Math.round(s.lng * 1e5);
    }

    private static class RouteCandidate {
        String source; // GBIS | SEOUL
        String id;
        String name;
        String desc;
        BusApi.SeoulRoute seoulRoute;
        BusApi.GbisRoute gbisRoute;
    }

    private void searchSeoulRoutesAndPick(final BusStop boardStop, final String routeName) {
        busStatus.setText("노선 '" + routeName + "'을 찾는 중… (경기도 · 서울)");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<RouteCandidate> cands = new ArrayList<>();
                StringBuilder errs = new StringBuilder();
                try {
                    for (BusApi.GbisRoute g : BusApi.searchGbisRoutes(prefs.getDataKey(), routeName)) {
                        RouteCandidate c = new RouteCandidate();
                        c.source = "GBIS";
                        c.id = g.routeId;
                        c.name = g.routeName;
                        c.gbisRoute = g;
                        c.desc = "경기도 · " + g.routeTypeName + (g.startStationName.isEmpty() ? "" : " · " + g.startStationName + " ↔ " + g.endStationName);
                        cands.add(c);
                    }
                } catch (Exception e) {
                    errs.append("경기: ").append(e.getMessage()).append(" ");
                }
                try {
                    for (BusApi.SeoulRoute r : BusApi.searchSeoulRoutes(prefs.getDataKey(), routeName)) {
                        RouteCandidate c = new RouteCandidate();
                        c.source = "SEOUL";
                        c.id = r.busRouteId;
                        c.name = r.busRouteNm;
                        c.seoulRoute = r;
                        c.desc = "서울 · " + r.busRouteAbrv;
                        cands.add(c);
                    }
                } catch (Exception e) {
                    errs.append("서울: ").append(e.getMessage());
                }
                final String ferr = errs.toString().trim();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (cands.isEmpty()) {
                            busStatus.setText("노선을 찾지 못했습니다." + (ferr.isEmpty() ? "" : " (" + ferr + ")"));
                            Toast.makeText(MainActivity.this, "노선을 찾지 못했습니다", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        final List<RouteCandidate> show = cands.size() > 40 ? cands.subList(0, 40) : cands;
                        List<String> labels = new ArrayList<>();
                        for (RouteCandidate c : show) labels.add(c.name + "  ·  " + c.desc);
                        AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this);
                        b.setTitle("노선 선택 (" + show.size() + "개)");
                        b.setAdapter(makeTextAdapter(labels), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                if (which < 0 || which >= show.size()) return;
                                dialog.dismiss();
                                RouteCandidate c = show.get(which);
                                if ("GBIS".equals(c.source)) {
                                    BusApi.BusArrival arr = new BusApi.BusArrival();
                                    arr.routeId = c.gbisRoute.routeId;
                                    arr.routeName = c.gbisRoute.routeName;
                                    arr.routeTypeCd = c.gbisRoute.routeTypeCd;
                                    arr.routeDestName = c.gbisRoute.endStationName;
                                    showGbisRouteFlow(boardStop, arr);
                                } else {
                                    loadSeoulRouteStations(boardStop, c.seoulRoute);
                                }
                            }
                        });
                        b.setNegativeButton("취소", null);
                        b.show();
                    }
                });
            }
        }).start();
    }

    private BusApi.RouteStation findBoardStationInSeoulRoute(BusStop boardStop, List<BusApi.RouteStation> all) {
        // 1) stationId 일치 (서울 정류장)
        for (BusApi.RouteStation r : all) {
            if (!boardStop.stationId.isEmpty() && r.stationId.equals(boardStop.stationId)) return r;
        }
        // 2) 이름 일치 (공백 무시)
        String bn = boardStop.name.replace(" ", "");
        for (BusApi.RouteStation r : all) {
            if (r.stationName.replace(" ", "").equals(bn)) return r;
        }
        // 3) 150m 내 최근접 정류장
        BusApi.RouteStation best = null;
        double bestD = 150.0;
        for (BusApi.RouteStation r : all) {
            double d = SubwayRepository.haversineMeters(boardStop.lat, boardStop.lng, r.lat, r.lng);
            if (d < bestD) {
                bestD = d;
                best = r;
            }
        }
        return best;
    }

    private void loadSeoulRouteStations(final BusStop boardStop, final BusApi.SeoulRoute route) {
        busStatus.setText(route.busRouteNm + " 노선 정류소를 불러오는 중…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<BusApi.RouteStation> rs = null;
                String err = null;
                try {
                    rs = BusApi.getSeoulRouteStations(prefs.getDataKey(), route.busRouteId);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final List<BusApi.RouteStation> frs = rs;
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (frs == null || frs.isEmpty()) {
                            busStatus.setText("정류소 정보를 불러오지 못했습니다." + (ferr == null ? "" : " (" + ferr + ")"));
                            Toast.makeText(MainActivity.this, "정류소를 불러오지 못했습니다", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Collections.sort(frs, new Comparator<BusApi.RouteStation>() {
                            @Override
                            public int compare(BusApi.RouteStation a, BusApi.RouteStation b) {
                                return Integer.compare(a.stationSeq, b.stationSeq);
                            }
                        });
                        BusApi.RouteStation board = findBoardStationInSeoulRoute(boardStop, frs);
                        if (board == null) {
                            Toast.makeText(MainActivity.this, "이 정류장을 지나는 노선이 아닙니다", Toast.LENGTH_LONG).show();
                            return;
                        }
                        final int boardSeq = board.stationSeq;
                        final List<BusApi.RouteStation> after = new ArrayList<>();
                        for (BusApi.RouteStation r : frs) {
                            if (r.stationSeq > boardSeq) after.add(r);
                        }
                        if (after.isEmpty()) {
                            Toast.makeText(MainActivity.this, "하차 정류장 후보가 없습니다", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        List<String> labels = new ArrayList<>();
                        for (BusApi.RouteStation r : after) labels.add(r.stationName + "  (" + r.stationSeq + "번째 정류소)");
                        AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this);
                        b.setTitle(route.busRouteNm + " · 하차 정류장 선택 (" + after.size() + "개)");
                        b.setAdapter(makeTextAdapter(labels), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                if (which < 0 || which >= after.size()) return;
                                dialog.dismiss();
                                BusApi.RouteStation alight = after.get(which);
                                buildSeoulLeg(boardStop, route, frs, boardSeq, alight);
                            }
                        });
                        b.setNegativeButton("취소", null);
                        b.show();
                    }
                });
            }
        }).start();
    }

    private void buildSeoulLeg(BusStop boardStop, BusApi.SeoulRoute route, List<BusApi.RouteStation> all,
                               int boardSeq, BusApi.RouteStation alight) {
        RouteLeg leg = new RouteLeg();
        leg.type = RouteLeg.TYPE_BUS;
        leg.lineName = route.busRouteNm;
        leg.routeName = route.busRouteNm;
        leg.routeId = route.busRouteId;
        leg.routeSource = "SEOUL";
        leg.lineColor = busColorForSeoulRoute(route.routeType);
        leg.fromName = boardStop.name;
        leg.fromLat = boardStop.lat;
        leg.fromLng = boardStop.lng;
        leg.fromId = boardStop.stationId;
        leg.boardOrder = boardSeq;
        leg.toName = alight.stationName;
        leg.toLat = alight.lat;
        leg.toLng = alight.lng;
        leg.toId = alight.stationId;
        leg.staOrder = alight.stationSeq;
        leg.dir = "노선 진행 방향";

        boolean hasBoard = false;
        for (BusApi.RouteStation r : all) {
            if (r.stationSeq < boardSeq) continue;
            if (r.stationSeq > alight.stationSeq) break;
            StopPoint sp = new StopPoint(r.stationName, r.lat, r.lng, r.stationId);
            if (r.stationSeq == boardSeq) {
                sp.name = boardStop.name;
                sp.lat = boardStop.lat;
                sp.lng = boardStop.lng;
                leg.fromId = r.stationId;
                hasBoard = true;
            }
            leg.stops.add(sp);
        }
        if (!hasBoard) {
            leg.stops.add(0, new StopPoint(boardStop.name, boardStop.lat, boardStop.lng, boardStop.stationId));
        }
        if (leg.stops.size() < 2) {
            Toast.makeText(this, "구간 정류장이 부족합니다", Toast.LENGTH_SHORT).show();
            return;
        }
        appendLeg(leg);
    }

    // ================= 내 경로 / 즐겨찾기 =================

    private void setupPlan() {
        findViewById(R.id.planStartBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (draft == null || draft.legs.isEmpty()) {
                    Toast.makeText(MainActivity.this, "구성된 경로가 없습니다. 지하철·버스 탭에서 구간을 추가하세요.", Toast.LENGTH_SHORT).show();
                    return;
                }
                RoutePlan p = new RoutePlan(draft.name, draft.legs);
                startAlarm(p);
            }
        });
        findViewById(R.id.planSaveBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveDraftAsFavorite();
            }
        });
        findViewById(R.id.planClearBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (draft == null || draft.legs.isEmpty()) return;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("경로 비우기")
                        .setMessage("현재 구성 중인 구간을 모두 지웁니다. 즐겨찾기는 유지됩니다.")
                        .setPositiveButton("비우기", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                draft = new RoutePlan();
                                RouteStore.clearDraft(MainActivity.this);
                                renderPlan();
                                scrollPlanToTop();
                            }
                        })
                        .setNegativeButton("취소", null)
                        .show();
            }
        });
        if (planReverseBtn != null) {
            planReverseBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    reverseDraftRoute();
                }
            });
        }
    }

    /** v2.5: ⇄ 역방향 — 구간 순서를 뒤집고 각 구간의 출발↔도착·정류장을 반전해 즉시 저장·표시한다. */
    private void reverseDraftRoute() {
        if (draft == null || draft.legs.isEmpty()) {
            Toast.makeText(this, "먼저 경로를 구성하세요. 지하철·버스 탭에서 구간을 추가하면 역방향으로 뒤집을 수 있어요.", Toast.LENGTH_SHORT).show();
            return;
        }
        RouteReverser.Result r = RouteReverser.reverse(draft.legs, repo);
        if (!r.ok) {
            Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
            return;
        }
        draft.legs = r.legs;
        RouteStore.saveDraft(this, draft);
        renderPlan();
        scrollPlanToTop();
        if (trainPanel != null && currentTab == 3) refreshTrainTab();
        Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
    }

    /** v2.5: 내 경로 목록이 스크롤 중간에서 다시 그려져 상단 카드가 잘려 보이지 않게 맨 위부터 보여 준다. */
    private void scrollPlanToTop() {
        if (planPanel instanceof ScrollView) {
            final ScrollView sv = (ScrollView) planPanel;
            sv.scrollTo(0, 0);
            sv.post(new Runnable() {
                @Override
                public void run() {
                    sv.scrollTo(0, 0);
                }
            });
        }
    }

    private void saveDraftAsFavorite() {
        if (draft == null || draft.legs.isEmpty()) {
            Toast.makeText(this, "저장할 경로가 없습니다", Toast.LENGTH_SHORT).show();
            return;
        }
        final EditText et = new EditText(this);
        styleEditText(et, "경로 이름 (예: 출근, 퇴근)");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        box.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("즐겨찾기 저장")
                .setView(box)
                .setPositiveButton("저장", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        String name = et.getText().toString().trim();
                        if (name.isEmpty()) name = draft.shortTitle();
                        RoutePlan fav = new RoutePlan(name, draft.legs);
                        RouteStore.addFavorite(MainActivity.this, fav);
                        renderFavorites();
                        Toast.makeText(MainActivity.this, "'" + name + "' 즐겨찾기에 저장했습니다", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void renderAll() {
        renderPlan();
        renderBusNotice();
    }

    private void renderPlan() {
        renderDraft();
        renderFavorites();
    }

    private void renderDraft() {
        draftLegsBox.removeAllViews();
        if (draft == null || draft.legs.isEmpty()) {
            draftEmpty.setVisibility(View.VISIBLE);
            scrollPlanToTop();
            return;
        }
        draftEmpty.setVisibility(View.GONE);
        for (int i = 0; i < draft.legs.size(); i++) {
            final int index = i;
            final RouteLeg leg = draft.legs.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBackgroundResource(R.drawable.bg_row);
            row.setPadding(dp(12), dp(12), dp(8), dp(12));
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(8);
            row.setLayoutParams(rlp);

            row.addView(colorBar(leg.lineColor));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(10);
            texts.setLayoutParams(tlp);

            TextView t1 = new TextView(this);
            t1.setText((i + 1) + ". " + leg.lineLabel() + "  " + leg.fromName + " → " + leg.toName);
            t1.setTextColor(color(R.color.text_primary));
            t1.setTextSize(15f);
            t1.setTypeface(null, android.graphics.Typeface.BOLD);
            texts.addView(t1);

            TextView t2 = new TextView(this);
            String sub = leg.stopsBetween() + "개 " + (leg.isBus() ? "정류장" : "역");
            if (leg.dir != null && !leg.dir.isEmpty()) sub += " · " + leg.dir;
            t2.setText(sub);
            t2.setTextColor(color(R.color.text_secondary));
            t2.setTextSize(13f);
            t2.setPadding(0, dp(2), 0, 0);
            texts.addView(t2);
            row.addView(texts);

            TextView remove = new TextView(this);
            remove.setText("✕");
            remove.setTextColor(color(R.color.danger));
            remove.setTextSize(18f);
            remove.setPadding(dp(10), dp(6), dp(10), dp(6));
            remove.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (index < draft.legs.size()) {
                        draft.legs.remove(index);
                        RouteStore.saveDraft(MainActivity.this, draft);
                        renderDraft();
                    }
                }
            });
            row.addView(remove);
            draftLegsBox.addView(row);
        }
        scrollPlanToTop();
    }

    private MaterialButton makeSmallButton(String text, int bg, int textColor, int strokeColor) {
        MaterialButton b = new MaterialButton(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setCornerRadius(dp(12));
        b.setBackgroundTintList(ColorStateList.valueOf(bg));
        b.setTextColor(textColor);
        if (strokeColor != 0) {
            b.setStrokeColor(ColorStateList.valueOf(strokeColor));
            b.setStrokeWidth(dp(1));
        }
        b.setMinHeight(dp(42));
        b.setInsetTop(0);
        b.setInsetBottom(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        return b;
    }

    private void renderFavorites() {
        favoritesBox.removeAllViews();
        List<RoutePlan> favs = RouteStore.loadFavorites(this);
        if (favs.isEmpty()) {
            favEmpty.setVisibility(View.VISIBLE);
            return;
        }
        favEmpty.setVisibility(View.GONE);
        for (int fi = 0; fi < favs.size(); fi++) {
            final RoutePlan fav = favs.get(fi);
            final int favIndex = fi;
            final int favCount = favs.size();
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackgroundResource(R.drawable.bg_row);
            row.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(8);
            row.setLayoutParams(rlp);

            // v2.5: 제목 줄 오른쪽에 ▲/▼ 순서 이동 버튼 (맨 위 ▲ · 맨 아래 ▼ 비활성)
            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView t1 = new TextView(this);
            t1.setText("⭐ " + (fav.name.isEmpty() ? "경로" : fav.name));
            t1.setTextColor(color(R.color.text_primary));
            t1.setTextSize(15f);
            t1.setTypeface(null, android.graphics.Typeface.BOLD);
            LinearLayout.LayoutParams t1lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            t1.setLayoutParams(t1lp);
            titleRow.addView(t1);
            titleRow.addView(makeFavoriteMoveButton("▲", "fav_move_up", "즐겨찾기 위로 이동",
                    FavoriteOrder.canMoveUp(favIndex), fav, -1));
            titleRow.addView(makeFavoriteMoveButton("▼", "fav_move_down", "즐겨찾기 아래로 이동",
                    FavoriteOrder.canMoveDown(favIndex, favCount), fav, 1));
            row.addView(titleRow);

            TextView t2 = new TextView(this);
            t2.setText(fav.summary());
            t2.setTextColor(color(R.color.text_secondary));
            t2.setTextSize(13f);
            t2.setPadding(0, dp(3), 0, dp(8));
            row.addView(t2);

            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            MaterialButton start = makeSmallButton("▶ 알림 시작", color(R.color.accent_dark), Color.WHITE, 0);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            start.setLayoutParams(blp);
            start.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    RoutePlan copy = new RoutePlan(fav.name, fav.legs);
                    startAlarm(copy);
                }
            });
            btns.addView(start);

            MaterialButton del = makeSmallButton("삭제", color(R.color.card2), color(R.color.danger), color(R.color.danger));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.5f);
            dlp.leftMargin = dp(8);
            del.setLayoutParams(dlp);
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("즐겨찾기 삭제")
                            .setMessage("'" + fav.name + "' 경로를 삭제할까요?")
                            .setPositiveButton("삭제", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface dialog, int which) {
                                    RouteStore.removeFavorite(MainActivity.this, fav.id);
                                    renderFavorites();
                                }
                            })
                            .setNegativeButton("취소", null)
                            .show();
                }
            });
            btns.addView(del);
            row.addView(btns);
            favoritesBox.addView(row);
        }
    }

    /** v2.5: 즐겨찾기 카드의 ▲/▼ 이동 버튼. 비활성이면 흐리게 표시하고 클릭을 받지 않는다. */
    private TextView makeFavoriteMoveButton(String label, String tag, String desc,
                                            boolean enabled, final RoutePlan fav, final int delta) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(13f);
        b.setGravity(Gravity.CENTER);
        b.setTag(tag);
        b.setContentDescription(desc);
        b.setBackgroundResource(R.drawable.bg_chip);
        b.setTextColor(color(enabled ? R.color.text_primary : R.color.hint));
        b.setAlpha(enabled ? 1f : 0.35f);
        b.setMinWidth(dp(38));
        b.setMinHeight(dp(32));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        b.setLayoutParams(lp);
        b.setEnabled(enabled);
        b.setClickable(enabled);
        if (enabled) {
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (RouteStore.moveFavorite(MainActivity.this, fav.id, delta)) {
                        renderFavorites();
                    }
                }
            });
        }
        return b;
    }

    // ================= 지하철 역 실시간 도착정보 (v2.2) =================

    private void refreshArrivalIfAny() {
        if (arrivalStationName != null && !arrivalStationName.isEmpty()) {
            loadStationArrival(arrivalStationName);
        }
    }

    private void loadStationArrival(final String stationName) {
        if (stationName == null || stationName.isEmpty()) return;
        arrivalStationName = stationName;
        final int seq = ++arrivalSeq;
        subwayArrivalCard.setVisibility(View.VISIBLE);
        subwayArrivalTitle.setText("🕒 " + stationName + "역 실시간 도착정보");
        subwayArrivalRows.removeAllViews();
        final String key = prefs.getSeoulKey();
        if (key.isEmpty()) {
            subwayArrivalStatus.setText("서울 열린데이터광장 인증키가 없어 실시간 도착정보를 불러올 수 없어요.");
            return;
        }
        subwayArrivalStatus.setText("실시간 도착정보를 불러오는 중…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<SeoulSubwayApi.Arrival> arr = null;
                String err = null;
                try {
                    arr = SeoulSubwayApi.getArrivals(key, repo.apiStationName(stationName));
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final List<SeoulSubwayApi.Arrival> farr = arr;
                final String ferr = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != arrivalSeq) return; // 더 새로운 요청이 있으면 버린다
                        renderArrivalRows(stationName, farr, ferr);
                    }
                });
            }
        }).start();
    }

    /** v2.6: 노선 배지를 파스텔 칩(연한 노선색 배경 + 진한 노선색 글씨 + 부드러운 테두리)으로 꾸민다. */
    private void stylePastelLineBadge(TextView badge, int lineColor) {
        int bg = blend(lineColor, 0xFFFFFFFF, 0.90f);
        int border = blend(lineColor, 0xFFFFFFFF, 0.58f);
        int ink = blend(lineColor, 0xFF3B312B, 0.66f);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(dp(999));
        g.setStroke(dp(1), border);
        badge.setBackground(g);
        badge.setTextColor(ink);
    }

    private static int blend(int c, int toward, float t) {
        int r = (int) (Color.red(c) * (1f - t) + Color.red(toward) * t);
        int g = (int) (Color.green(c) * (1f - t) + Color.green(toward) * t);
        int b = (int) (Color.blue(c) * (1f - t) + Color.blue(toward) * t);
        return Color.rgb(Math.min(255, r), Math.min(255, g), Math.min(255, b));
    }

    private void renderArrivalRows(String stationName, List<SeoulSubwayApi.Arrival> arr, String err) {
        subwayArrivalRows.removeAllViews();
        if (arr == null || arr.isEmpty()) {
            subwayArrivalStatus.setText("실시간 도착정보를 불러오지 못했어요" + (err == null || err.isEmpty() ? " (도착 예정 열차 없음)" : " · " + err)
                    + "\n이 노선은 실시간 도착정보를 지원하지 않거나 잠시 연결이 원활하지 않을 수 있어요.");
            return;
        }
        subwayArrivalStatus.setText(stationName + "역 도착 예정 열차 " + arr.size() + "개 · 15~30초마다 바뀌어요");
        int limit = Math.min(arr.size(), 6);
        for (int i = 0; i < limit; i++) {
            SeoulSubwayApi.Arrival a = arr.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(5), 0, dp(5));
            row.setGravity(Gravity.CENTER_VERTICAL);

            // 노선 배지
            SubwayRepository.LineInfo li = null;
            try {
                li = repo.getLineBySubwayId(Integer.parseInt(a.subwayId));
            } catch (Exception ignored) {
            }
            TextView badge = new TextView(this);
            badge.setText(li == null ? "지하철" : li.name);
            badge.setTextSize(11f);
            badge.setTypeface(null, android.graphics.Typeface.BOLD);
            stylePastelLineBadge(badge, parseColor(li == null ? "#5B8DEF" : li.color, 0xFF5B8DEF));
            badge.setPadding(dp(9), dp(3), dp(9), dp(3));
            row.addView(badge);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(9);
            texts.setLayoutParams(tlp);

            TextView t1 = new TextView(this);
            String dir = (a.updnLine == null || a.updnLine.isEmpty() ? "" : a.updnLine + " · ") + (a.trainLineNm == null ? "" : a.trainLineNm);
            t1.setText(dir);
            t1.setTextColor(color(R.color.text_primary));
            t1.setTextSize(13f);
            texts.addView(t1);

            TextView t2 = new TextView(this);
            String type = a.isExpress() ? "급행" : a.typeLabel();
            t2.setText(a.arrivalSummary() + (type.isEmpty() ? "" : " · " + type));
            boolean soon = a.arrivalSummary().contains("곧");
            t2.setTextColor(soon ? color(R.color.ok) : color(R.color.warn));
            t2.setTextSize(14f);
            t2.setTypeface(null, android.graphics.Typeface.BOLD);
            texts.addView(t2);

            row.addView(texts);
            subwayArrivalRows.addView(row);
        }
    }

    // ================= 내 열차 (v2.2) =================

    private void setupTrain() {
        buildFilterChips();
        metroMap.setStationTapListener(new MetroMapView.OnStationTapListener() {
            @Override
            public void onStationTap(SubwayRepository.StationInfo info) {
                if (info == null) {
                    trainSelectedStation.setVisibility(View.GONE);
                    return;
                }
                String lines = info.linesDisplay == null || info.linesDisplay.isEmpty() ? "" : " · " + info.linesDisplay;
                trainSelectedStation.setText("📍 " + info.name + "역" + lines);
                trainSelectedStation.setVisibility(View.VISIBLE);
                uiHandler.removeCallbacks(hideSelectedRunnable);
                uiHandler.postDelayed(hideSelectedRunnable, 4000L);
                // v2.5: 역 탭 → 실시간 도착 정보 + 공식 시간표 다이얼로그
                showStationInfoDialog(info);
            }
        });
        findViewById(R.id.trainFocusBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!AlarmState.running) {
                    Toast.makeText(MainActivity.this, "아직 알림을 시작하지 않았어요. 경로를 시작하면 내 열차로 포커스합니다.", Toast.LENGTH_SHORT).show();
                }
                metroMap.focusOnMyTrain();
            }
        });
        findViewById(R.id.trainFitBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                metroMap.resetFit();
            }
        });
        findViewById(R.id.trainFullscreenBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setFullscreenMap(true);
            }
        });
        fullscreenCloseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setFullscreenMap(false);
            }
        });
        // 카드/칩/컨트롤 높이가 바뀌면(텍스트 줄바꿈·폰트 크기 등) 지도 높이를 다시 계산한다.
        View trainContent = findViewById(R.id.trainContent);
        if (trainContent != null) {
            trainContent.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (currentTab == 3 && !fullscreenMap) adjustTrainMapHeight();
                }
            });
        }
    }

    /**
     * v2.5: 노선도에서 탭한 역의 실시간 도착 정보 + 공식 시간표 다이얼로그를 띄운다.
     * 네트워크/파싱 오류가 나도 다이얼로그 안에서 안내만 하고 앱은 절대 크래시하지 않는다.
     */
    void showStationInfoDialog(SubwayRepository.StationInfo info) {
        if (info == null) return;
        try {
            StationInfoDialog sheet = new StationInfoDialog(this, prefs, repo, info);
            sheet.show();
        } catch (Exception e) {
            Toast.makeText(this, "역 정보를 여는 중 문제가 발생했어요: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void buildFilterChips() {
        trainFilterChips.removeAllViews();
        addFilterChip("전체", null);
        addFilterChip("내 노선", "MINE");
        for (SubwayRepository.LineInfo li : repo.getLines().values()) {
            addFilterChip(li.name, li.id);
        }
    }

    private void addFilterChip(String label, final String filter) {
        final TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(12f);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(9), dp(4), dp(9), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        chip.setLayoutParams(lp);
        chip.setTag(filter);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lineFilter = filter;
                metroMap.setLineFilter(filter);
                styleFilterChips();
            }
        });
        trainFilterChips.addView(chip);
        styleFilterChips();
    }

    private void styleFilterChips() {
        for (int i = 0; i < trainFilterChips.getChildCount(); i++) {
            View child = trainFilterChips.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            Object tag = child.getTag();
            boolean selected = (lineFilter == null) ? (tag == null) : (tag != null && tag.equals(lineFilter));
            TextView chip = (TextView) child;
            chip.setBackgroundResource(selected ? R.drawable.bg_tab_on : R.drawable.bg_chip);
            chip.setTextColor(selected ? color(R.color.accent2) : color(R.color.text_secondary));
            chip.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
    }

    private void refreshTrainTab() {
        if (metroMap == null) return;
        if (AlarmState.running && AlarmState.plan != null && !AlarmState.plan.legs.isEmpty()) {
            RoutePlan plan = AlarmState.plan;
            int legIdx = Math.max(0, Math.min(plan.legs.size() - 1, AlarmState.legIndex));
            metroMap.setPlan(plan, legIdx, AlarmState.curStopIndex);

            String pos = AlarmState.trainPosText == null ? "" : AlarmState.trainPosText;
            if (pos.isEmpty()) pos = "내 열차 위치를 확인하는 중… (GPS·실시간 위치를 기다리는 중)";
            trainPosText.setText("📡 " + pos);
            trainPosText.setTextColor(color(R.color.text_primary));

            // v2.3: 2줄 요약 카드 — 둘째 줄은 환승/도착까지 남은 시간(없으면 위치 반영 문구)
            String detail = StatusFormatter.trainDetail(AlarmState.etaTransfer, AlarmState.etaDest, AlarmState.matchText);
            if (detail.isEmpty()) {
                trainSummaryDetail.setVisibility(View.GONE);
            } else {
                trainSummaryDetail.setVisibility(View.VISIBLE);
                trainSummaryDetail.setText(detail);
                trainSummaryDetail.setTextColor(color(R.color.warn));
            }

            if (AlarmState.myTrainActive) {
                metroMap.setMyTrain(true, AlarmState.myTrainLat, AlarmState.myTrainLng, "내 열차");
            } else {
                metroMap.setMyTrain(false, 0.0, 0.0, "내 열차");
            }
            updateFullscreenBar();
        } else {
            RoutePlan p = draft;
            if (p != null && !p.legs.isEmpty()) {
                metroMap.setPlan(p, -1, -1);
            } else {
                metroMap.setPlan(null, -1, -1);
            }
            metroMap.setMyTrain(false, 0.0, 0.0, "내 열차");
            trainPosText.setText("📡 경로를 시작하거나 GPS를 켜면 내 열차 위치가 표시돼요");
            trainPosText.setTextColor(color(R.color.text_secondary));
            if (p != null && !p.legs.isEmpty()) {
                trainSummaryDetail.setVisibility(View.VISIBLE);
                trainSummaryDetail.setText("📍 내 경로 구간을 노선도에 밝게 표시하고 있어요");
                trainSummaryDetail.setTextColor(color(R.color.accent2));
            } else {
                trainSummaryDetail.setVisibility(View.GONE);
            }
            updateFullscreenBar();
        }
        adjustTrainMapHeight();
    }

    /**
     * v2.3: 지도 컨테이너 높이를 뷰포트에 맞춰 조정한다.
     * - 일반 모드: 남는 공간을 모두 지도에 주되 최소 420dp 보장 (더 좁으면 스크롤).
     * - 전체 화면: 카드·칩·컨트롤이 모두 숨겨져 지도가 화면 전체를 차지한다.
     */
    private void adjustTrainMapHeight() {
        if (trainPanel == null || mapContainer == null) return;
        trainPanel.post(new Runnable() {
            @Override
            public void run() {
                if (currentTab != 3 || trainPanel.getHeight() <= 0) return;
                if (trainSummaryCard.getVisibility() == View.VISIBLE && trainSummaryCard.getHeight() == 0) {
                    return; // 아직 측정 전 — 다음 레이아웃/틱에서 계산
                }
                int viewport = trainPanel.getHeight();
                int chrome = 0;
                if (trainSummaryCard.getVisibility() == View.VISIBLE) chrome += trainSummaryCard.getHeight();
                if (trainChipsScroll.getVisibility() == View.VISIBLE) {
                    chrome += trainChipsScroll.getHeight() + topMarginOf(trainChipsScroll);
                }
                if (trainControlRow.getVisibility() == View.VISIBLE) {
                    chrome += trainControlRow.getHeight() + topMarginOf(trainControlRow);
                }
                int mapTop = topMarginOf(mapContainer);
                int targetH = Math.max(dp(420), viewport - chrome - mapTop);
                ViewGroup.LayoutParams lp = mapContainer.getLayoutParams();
                if (lp.height != targetH) {
                    lp.height = targetH;
                    mapContainer.setLayoutParams(lp);
                }
            }
        });
    }

    private int topMarginOf(View v) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) return ((ViewGroup.MarginLayoutParams) lp).topMargin;
        return 0;
    }

    // ================= 권한 / 위치 =================

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPermissionsIfNeeded() {
        List<String> req = new ArrayList<>();
        if (!hasLocationPermission()) {
            req.add(Manifest.permission.ACCESS_FINE_LOCATION);
            req.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (!req.isEmpty()) {
            ActivityCompat.requestPermissions(this, req.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS) {
            if (!hasLocationPermission()) {
                Toast.makeText(this, "위치 권한이 없으면 GPS 감시가 동작하지 않습니다. 설정에서 권한을 허용해 주세요.", Toast.LENGTH_LONG).show();
            }
        }
    }

    private Location getLastLocation() {
        try {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm == null || !hasLocationPermission()) return null;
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
            return l;
        } catch (Exception e) {
            return null;
        }
    }
}
