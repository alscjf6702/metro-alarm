package com.mincheol.metrobusalarm;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.switchmaterial.SwitchMaterial;
import com.mincheol.metrobusalarm.core.AlarmLogic;
import com.mincheol.metrobusalarm.core.AudioAlertPlayer;
import com.mincheol.metrobusalarm.data.ApiKeyPolicy;
import com.mincheol.metrobusalarm.data.AppPrefs;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.net.BusApi;
import com.mincheol.metrobusalarm.net.SeoulSubwayApi;

/** 설정: 알림 시점, GPS 반경, 이어폰 알림 옵션, API 키 2종 + 연결 테스트, 테스트 알림. */
public class SettingsActivity extends AppCompatActivity {
    private AppPrefs prefs;
    private AudioAlertPlayer player;

    private RadioGroup transferGroup, destGroup, subwayRadiusGroup, busRadiusGroup;
    private SwitchMaterial swTts, swVibrate, swNoEarphone, swAutoNext;
    private EditText seoulKeyInput, dataKeyInput;
    private TextView seoulKeyStatus, dataKeyStatus;
    private TextView settingsVersionText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.setUp(this);
        setContentView(R.layout.activity_settings);
        EdgeToEdge.applySystemBarPadding(findViewById(R.id.settingsRoot));
        prefs = new AppPrefs(this);
        player = new AudioAlertPlayer(this);

        findViewById(R.id.settingsBackBtn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        transferGroup = findViewById(R.id.transferGroup);
        destGroup = findViewById(R.id.destGroup);
        subwayRadiusGroup = findViewById(R.id.subwayRadiusGroup);
        busRadiusGroup = findViewById(R.id.busRadiusGroup);
        swTts = findViewById(R.id.swTts);
        swVibrate = findViewById(R.id.swVibrate);
        swNoEarphone = findViewById(R.id.swNoEarphone);
        swAutoNext = findViewById(R.id.swAutoNext);
        seoulKeyInput = findViewById(R.id.seoulKeyInput);
        dataKeyInput = findViewById(R.id.dataKeyInput);
        seoulKeyStatus = findViewById(R.id.seoulKeyStatus);
        dataKeyStatus = findViewById(R.id.dataKeyStatus);
        settingsVersionText = findViewById(R.id.settingsVersionText);
        // v2.5: 설정 화면 맨 아래 버전 문구는 BuildConfig.VERSION_NAME 을 자동 표시 (하드코딩 제거)
        if (settingsVersionText != null) {
            settingsVersionText.setText("타고내림 알림 v" + BuildConfig.VERSION_NAME
                    + " · 수도권 지하철·버스 통합 이어폰 하차 알림\n"
                    + "역·정류장 좌표: 서울 열린데이터광장 역코드, 공개 지하철 좌표 데이터, Wikidata, OpenStreetMap (2026-12 기준)");
        }

        loadValues();
        setupListeners();
        setupKeyButtons();
        setupTestButtons();
    }

    private void loadValues() {
        int t = prefs.getTransferThreshold();
        transferGroup.check(t == 1 ? R.id.rbTransfer1 : (t == 2 ? R.id.rbTransfer2 : R.id.rbTransfer3));
        int d = prefs.getDestThreshold();
        destGroup.check(d == 1 ? R.id.rbDest1 : (d == 2 ? R.id.rbDest2 : R.id.rbDest3));
        int sr = prefs.getSubwayRadius();
        subwayRadiusGroup.check(sr == 250 ? R.id.rbSub250 : (sr == 600 ? R.id.rbSub600 : R.id.rbSub400));
        int br = prefs.getBusRadius();
        busRadiusGroup.check(br == 120 ? R.id.rbBus120 : (br == 350 ? R.id.rbBus350 : R.id.rbBus200));

        swTts.setChecked(prefs.isTtsEnabled());
        swVibrate.setChecked(prefs.isRepeatVibrate());
        swNoEarphone.setChecked(prefs.isSoundWithoutEarphones());
        swAutoNext.setChecked(prefs.isAutoNextLeg());

        seoulKeyInput.setText(prefs.getStoredSeoulKey());
        dataKeyInput.setText(prefs.getStoredDataKey());
        renderKeyStatus();
    }

    /**
     * 키 상태 문구만 표시한다 (v2.1). 기본 내장 키가 있으면 키 원문을 입력창에 채우지 않고
     * "기본 내장 키 사용 중 (앱에 내장됨)"처럼 상태만 보여 준다.
     */
    private void renderKeyStatus() {
        seoulKeyStatus.setTextColor(getColor(R.color.text_secondary));
        seoulKeyStatus.setText("상태: " + ApiKeyPolicy.statusLabel(
                prefs.getStoredSeoulKey(), BuildConfig.DEFAULT_SEOUL_SUBWAY_API_KEY));
        dataKeyStatus.setTextColor(getColor(R.color.text_secondary));
        dataKeyStatus.setText("상태: " + ApiKeyPolicy.statusLabel(
                prefs.getStoredDataKey(), BuildConfig.DEFAULT_PUBLIC_DATA_BUS_API_KEY));
    }

    private void setupListeners() {
        transferGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                prefs.setTransferThreshold(checkedId == R.id.rbTransfer1 ? 1 : (checkedId == R.id.rbTransfer2 ? 2 : 3));
            }
        });
        destGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                prefs.setDestThreshold(checkedId == R.id.rbDest1 ? 1 : (checkedId == R.id.rbDest2 ? 2 : 3));
            }
        });
        subwayRadiusGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                prefs.setSubwayRadius(checkedId == R.id.rbSub250 ? 250 : (checkedId == R.id.rbSub600 ? 600 : 400));
            }
        });
        busRadiusGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                prefs.setBusRadius(checkedId == R.id.rbBus120 ? 120 : (checkedId == R.id.rbBus350 ? 350 : 200));
            }
        });
        swTts.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                prefs.setTtsEnabled(isChecked);
            }
        });
        swVibrate.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                prefs.setRepeatVibrate(isChecked);
            }
        });
        swNoEarphone.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                prefs.setSoundWithoutEarphones(isChecked);
            }
        });
        swAutoNext.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                prefs.setAutoNextLeg(isChecked);
            }
        });
    }

    private void setupKeyButtons() {
        findViewById(R.id.btnSaveSeoulKey).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setSeoulKey(seoulKeyInput.getText().toString());
                renderKeyStatus();
                Toast.makeText(SettingsActivity.this, "서울 열린데이터광장 인증키를 저장했습니다 (비워 두면 기본 내장 키 사용)", Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.btnSaveDataKey).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.setDataKey(dataKeyInput.getText().toString());
                renderKeyStatus();
                Toast.makeText(SettingsActivity.this, "공공데이터포털 인증키를 저장했습니다 (비워 두면 기본 내장 키 사용)", Toast.LENGTH_SHORT).show();
            }
        });
        final Button testSeoul = findViewById(R.id.btnTestSeoulKey);
        testSeoul.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 입력창이 비어 있으면 빌드 시 내장된 기본 키로 테스트한다
                final String key = ApiKeyPolicy.resolveKey(
                        seoulKeyInput.getText().toString(), BuildConfig.DEFAULT_SEOUL_SUBWAY_API_KEY);
                seoulKeyStatus.setTextColor(getColor(R.color.text_secondary));
                seoulKeyStatus.setText("연결 테스트 중…");
                testSeoul.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String result = SeoulSubwayApi.testKey(key);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                seoulKeyStatus.setText(result);
                                seoulKeyStatus.setTextColor(result.startsWith("✅") ? getColor(R.color.ok) : getColor(R.color.danger));
                                testSeoul.setEnabled(true);
                            }
                        });
                    }
                }).start();
            }
        });
        final Button testData = findViewById(R.id.btnTestDataKey);
        testData.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 입력창이 비어 있으면 빌드 시 내장된 기본 키로 테스트한다
                final String key = ApiKeyPolicy.resolveKey(
                        dataKeyInput.getText().toString(), BuildConfig.DEFAULT_PUBLIC_DATA_BUS_API_KEY);
                dataKeyStatus.setTextColor(getColor(R.color.text_secondary));
                dataKeyStatus.setText("연결 테스트 중…");
                testData.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String result = BusApi.testKey(key);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                dataKeyStatus.setText(result);
                                boolean anyOk = result.contains("✅");
                                dataKeyStatus.setTextColor(anyOk ? getColor(R.color.ok) : getColor(R.color.danger));
                                testData.setEnabled(true);
                            }
                        });
                    }
                }).start();
            }
        });
    }

    private void setupTestButtons() {
        findViewById(R.id.btnTestSubwayTransfer).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RouteLeg next = new RouteLeg();
                next.type = RouteLeg.TYPE_SUBWAY;
                next.lineName = "2호선";
                String speech = AlarmLogic.buildAnnouncement(true, 1, "구로", false, next);
                playSample(speech);
            }
        });
        findViewById(R.id.btnTestSubwayArrival).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String speech = AlarmLogic.buildAnnouncement(false, 1, "서울", false, null);
                playSample(speech);
            }
        });
        findViewById(R.id.btnTestBus).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String speech = AlarmLogic.buildAnnouncement(false, 1, "병점역", true, null);
                playSample(speech);
            }
        });
    }

    private void playSample(String speech) {
        boolean ear = AudioAlertPlayer.isHeadphonesConnected(this);
        Toast.makeText(this, (ear ? "이어폰 감지됨 · " : "이어폰 미연결 · ") + speech, Toast.LENGTH_LONG).show();
        if (!ear && !prefs.isSoundWithoutEarphones()) {
            Toast.makeText(this, "'이어폰 미연결 시에도 소리 안내'가 꺼져 있어 진동만 울립니다", Toast.LENGTH_SHORT).show();
        }
        player.playTest(speech, prefs.isTtsEnabled(), prefs.isSoundWithoutEarphones());
    }

    @Override
    protected void onDestroy() {
        if (player != null) player.release();
        super.onDestroy();
    }
}
