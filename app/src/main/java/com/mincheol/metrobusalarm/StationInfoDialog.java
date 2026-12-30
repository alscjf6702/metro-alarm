package com.mincheol.metrobusalarm;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.mincheol.metrobusalarm.core.TimetableParser;
import com.mincheol.metrobusalarm.data.AppPrefs;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.StopPoint;
import com.mincheol.metrobusalarm.net.SeoulSubwayApi;
import com.mincheol.metrobusalarm.net.TimetableApi;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * v2.5: 노선도(MetroMapView)에서 역을 탭하면 뜨는 역 정보 다이얼로그.
 *  - 섹션 1: 실시간 도착 정보 (SeoulSubwayApi.getArrivals, 상행/하행·외선/내선·방면·남은 분)
 *  - 섹션 2: 공식 시간표 (SearchInfoBySubwayNameService 로 역 코드 → SearchSTNTimeTableByIDService)
 *            평일(1)/토요일(2)/휴일(3) · 상행(1)/하행(2) 전환, 지금 이후 다가오는 열차 시각
 *  - 모든 네트워크 호출은 백그라운드 스레드 + Activity 종료/다이얼로그 닫힘 확인 후 UI 반영(크래시 방지).
 */
public class StationInfoDialog {

    private final Activity host;
    private final AppPrefs prefs;
    private final SubwayRepository repo;
    private final SubwayRepository.StationInfo info;

    private AlertDialog dialog;
    private View content;
    private TextView titleView, arrivalStatus, timetableStatus, timetableSummary;
    private LinearLayout badgesBox, arrivalRows, timetableRows;
    private TextView chipWeekday, chipSaturday, chipHoliday, chipUp, chipDown;

    private int weekTag = 1;
    private int inoutTag = 1;
    private int arrivalSeq = 0;
    private int ttSeq = 0;
    private volatile boolean closed = false;
    private TimetableParser.StationCode stationCode;

    public StationInfoDialog(Activity host, AppPrefs prefs, SubwayRepository repo,
                             SubwayRepository.StationInfo info) {
        this.host = host;
        this.prefs = prefs;
        this.repo = repo;
        this.info = info;
        Calendar now = Calendar.getInstance();
        this.weekTag = TimetableApi.defaultWeekTag(now);
        this.inoutTag = 1;
    }

    private int dp(int v) {
        return Math.round(v * host.getResources().getDisplayMetrics().density);
    }

    private int color(int res) {
        return ContextCompat.getColor(host, res);
    }

    public AlertDialog getDialog() {
        return dialog;
    }

    public void show() {
        if (host == null || info == null || host.isFinishing() || host.isDestroyed()) return;
        content = LayoutInflater.from(host).inflate(R.layout.dialog_station_info, null);
        titleView = content.findViewById(R.id.stationDialogTitle);
        badgesBox = content.findViewById(R.id.stationDialogBadges);
        arrivalStatus = content.findViewById(R.id.stationArrivalStatus);
        arrivalRows = content.findViewById(R.id.stationArrivalRows);
        timetableStatus = content.findViewById(R.id.stationTimetableStatus);
        timetableSummary = content.findViewById(R.id.stationTimetableSummary);
        timetableRows = content.findViewById(R.id.stationTimetableRows);
        chipWeekday = content.findViewById(R.id.ttChipWeekday);
        chipSaturday = content.findViewById(R.id.ttChipSaturday);
        chipHoliday = content.findViewById(R.id.ttChipHoliday);
        chipUp = content.findViewById(R.id.ttChipUp);
        chipDown = content.findViewById(R.id.ttChipDown);

        String nm = info.name == null ? "" : info.name;
        titleView.setText("🚉 " + nm + (nm.endsWith("역") ? "" : "역"));
        renderBadges();
        setupChips();

        dialog = new AlertDialog.Builder(host)
                .setView(content)
                .setNegativeButton("닫기", null)
                .create();
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                closed = true;
                arrivalSeq++;
                ttSeq++;
            }
        });
        dialog.show();

        styleChips();
        loadArrivals();
        loadTimetable();
    }

    private void renderBadges() {
        badgesBox.removeAllViews();
        if (info.lineIds == null) return;
        for (String lineId : info.lineIds) {
            SubwayRepository.LineInfo li = repo == null ? null : repo.getLine(lineId);
            if (li == null || li.name == null || li.name.isEmpty()) continue;
            TextView badge = new TextView(host);
            badge.setText(li.name);
            badge.setTextSize(11f);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setPadding(dp(9), dp(3), dp(9), dp(3));
            GradientDrawable g = new GradientDrawable();
            int c;
            try {
                c = android.graphics.Color.parseColor(li.color);
            } catch (Exception e) {
                c = 0xFF5B8DEF;
            }
            // v2.6: 파스텔 칩 — 연한 노선색 배경 + 진한 노선색 글씨 + 부드러운 테두리
            g.setColor(blend(c, 0xFFFFFFFF, 0.90f));
            g.setCornerRadius(dp(999));
            g.setStroke(dp(1), blend(c, 0xFFFFFFFF, 0.58f));
            badge.setBackground(g);
            badge.setTextColor(blend(c, 0xFF3B312B, 0.66f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(4);
            badgesBox.addView(badge, lp);
        }
    }

    private static int blend(int c, int toward, float t) {
        int r = (int) (android.graphics.Color.red(c) * (1f - t) + android.graphics.Color.red(toward) * t);
        int g = (int) (android.graphics.Color.green(c) * (1f - t) + android.graphics.Color.green(toward) * t);
        int b = (int) (android.graphics.Color.blue(c) * (1f - t) + android.graphics.Color.blue(toward) * t);
        return android.graphics.Color.rgb(Math.min(255, r), Math.min(255, g), Math.min(255, b));
    }

    private void setupChips() {
        chipWeekday.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectWeek(1);
            }
        });
        chipSaturday.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectWeek(2);
            }
        });
        chipHoliday.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectWeek(3);
            }
        });
        chipUp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectDir(1);
            }
        });
        chipDown.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectDir(2);
            }
        });
    }

    private void selectWeek(int w) {
        if (weekTag == w) return;
        weekTag = w;
        styleChips();
        loadTimetable();
    }

    private void selectDir(int d) {
        if (inoutTag == d) return;
        inoutTag = d;
        styleChips();
        loadTimetable();
    }

    private void styleChips() {
        styleChip(chipWeekday, weekTag == 1);
        styleChip(chipSaturday, weekTag == 2);
        styleChip(chipHoliday, weekTag == 3);
        styleChip(chipUp, inoutTag == 1);
        styleChip(chipDown, inoutTag == 2);
    }

    private void styleChip(TextView chip, boolean selected) {
        if (chip == null) return;
        chip.setBackgroundResource(selected ? R.drawable.bg_tab_on : R.drawable.bg_chip);
        chip.setTextColor(color(selected ? R.color.accent2 : R.color.text_secondary));
        chip.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
    }

    private boolean canPostUi() {
        return !closed && dialog != null && dialog.isShowing()
                && host != null && !host.isFinishing() && !host.isDestroyed();
    }

    private void postUi(final Runnable r) {
        if (host == null) return;
        host.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!canPostUi()) return;
                r.run();
            }
        });
    }

    // ---------- 섹션 1: 실시간 도착 정보 ----------

    private void loadArrivals() {
        final String key = prefs == null ? "" : prefs.getSeoulKey();
        if (key == null || key.trim().isEmpty()) {
            arrivalStatus.setText("서울 열린데이터광장 인증키가 없어 실시간 도착정보를 불러올 수 없어요.");
            return;
        }
        final int seq = ++arrivalSeq;
        arrivalRows.removeAllViews();
        arrivalStatus.setText("실시간 도착정보를 불러오는 중…");
        final String station = repo != null ? repo.apiStationName(info.name) : info.name;
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<SeoulSubwayApi.Arrival> arr = null;
                String err = null;
                try {
                    arr = SeoulSubwayApi.getArrivals(key, station);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final List<SeoulSubwayApi.Arrival> farr = arr;
                final String ferr = err;
                postUi(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != arrivalSeq) return;
                        renderArrivals(farr, ferr);
                    }
                });
            }
        }).start();
    }

    private void renderArrivals(List<SeoulSubwayApi.Arrival> arr, String err) {
        arrivalRows.removeAllViews();
        if (arr == null || arr.isEmpty()) {
            arrivalStatus.setText("실시간 도착정보를 불러오지 못했어요"
                    + (err == null || err.isEmpty() ? " (도착 예정 열차 없음)" : " · " + err)
                    + "\n이 노선은 실시간 도착정보를 지원하지 않거나 잠시 연결이 원활하지 않을 수 있어요.");
            return;
        }
        arrivalStatus.setText("도착 예정 열차 " + arr.size() + "개 · 상행/하행(외선/내선) 구분");
        int limit = Math.min(arr.size(), 8);
        for (int i = 0; i < limit; i++) {
            SeoulSubwayApi.Arrival a = arr.get(i);
            if (a == null) continue;
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(5), 0, dp(5));

            TextView dirBadge = new TextView(host);
            String updn = a.updnLine == null || a.updnLine.isEmpty() ? "도착" : a.updnLine;
            dirBadge.setText(updn);
            dirBadge.setTextSize(11f);
            dirBadge.setTypeface(null, Typeface.BOLD);
            dirBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
            GradientDrawable bg = new GradientDrawable();
            boolean up = updn.contains("상행") || updn.contains("외선");
            boolean down = updn.contains("하행") || updn.contains("내선");
            // v2.6: 파스텔 칩(상행=소프트 스카이, 하행=소프트 민트, 기타=피치)
            bg.setColor(color(up ? R.color.surface_blue : (down ? R.color.mint_bg : R.color.surface_soft)));
            bg.setStroke(dp(1), color(up ? R.color.sky : (down ? R.color.mint : R.color.stroke)));
            bg.setCornerRadius(dp(999));
            dirBadge.setBackground(bg);
            dirBadge.setTextColor(color(up ? R.color.accent2 : (down ? R.color.ok : R.color.text_secondary)));
            row.addView(dirBadge);

            LinearLayout texts = new LinearLayout(host);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(8);
            texts.setLayoutParams(tlp);

            TextView t1 = new TextView(host);
            String dest = a.bstatnNm == null || a.bstatnNm.isEmpty() ? "" : a.bstatnNm + " 방면";
            String line = a.trainLineNm == null ? "" : a.trainLineNm;
            String head = dest.isEmpty() ? line : (line.isEmpty() || line.contains(a.bstatnNm) ? (dest + (line.isEmpty() ? "" : " · " + line)) : dest + " · " + line);
            t1.setText(head.isEmpty() ? "방면 정보 없음" : head);
            t1.setTextColor(color(R.color.text_primary));
            t1.setTextSize(13f);
            texts.addView(t1);

            TextView t2 = new TextView(host);
            String summary = a.arrivalSummary();
            String type = a.isExpress() ? "급행" : "";
            t2.setText(summary + (type.isEmpty() ? "" : " · " + type));
            boolean soon = summary.contains("곧");
            t2.setTextColor(color(soon ? R.color.ok : R.color.warn));
            t2.setTextSize(13f);
            t2.setTypeface(null, Typeface.BOLD);
            texts.addView(t2);

            row.addView(texts);
            arrivalRows.addView(row);
        }
    }

    // ---------- 섹션 2: 공식 시간표 ----------

    private void loadTimetable() {
        final String key = prefs == null ? "" : prefs.getSeoulKey();
        if (key == null || key.trim().isEmpty()) {
            timetableStatus.setText("서울 인증키가 없어 공식 시간표를 불러올 수 없어요.");
            return;
        }
        final int seq = ++ttSeq;
        final int wk = weekTag;
        final int io = inoutTag;
        timetableRows.removeAllViews();
        timetableSummary.setText("");
        timetableStatus.setText("공식 시간표를 불러오는 중… (" + TimetableApi.weekLabel(wk) + " · "
                + TimetableApi.directionLabel(io) + ")");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    TimetableParser.StationCode sc = stationCode;
                    if (sc == null) {
                        List<TimetableParser.StationCode> codes = TimetableApi.findStationCodes(key, info.name);
                        List<String> preferred = TimetableApi.lineNamesFor(repo, info);
                        sc = TimetableApi.pickStationCode(codes, preferred);
                        if (sc == null) {
                            final String msg = "시간표를 불러오지 못했습니다 (역 코드 검색 결과 없음). 서울 열린데이터광장에서 '서울시 지하철역별 열차 시간표' 활용신청 또는 별도 키가 필요할 수 있어요.";
                            postUi(new Runnable() {
                                @Override
                                public void run() {
                                    if (seq != ttSeq) return;
                                    timetableStatus.setText(msg);
                                }
                            });
                            return;
                        }
                        stationCode = sc;
                    }
                    final TimetableParser.StationCode fsc = sc;
                    final List<TimetableParser.Entry> entries = TimetableApi.getTimetable(key, fsc.stationCd, wk, io);
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != ttSeq) return;
                            renderTimetable(fsc, entries, wk, io);
                        }
                    });
                } catch (final TimetableParser.TimetableException te) {
                    final String msg = TimetableParser.friendlyError(te.code, te.getMessage());
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != ttSeq) return;
                            stationCode = null; // 코드 캐시 무효화(권한/키 문제일 수 있음)
                            timetableStatus.setText(msg);
                        }
                    });
                } catch (final Exception e) {
                    final String msg = TimetableParser.friendlyError("", safeMsg(e));
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != ttSeq) return;
                            timetableStatus.setText(msg);
                        }
                    });
                }
            }
        }).start();
    }

    private static String safeMsg(Exception e) {
        if (e == null) return "";
        String m = e.getMessage();
        return m == null || m.trim().isEmpty() ? e.getClass().getSimpleName() : m;
    }

    private void renderTimetable(TimetableParser.StationCode sc, List<TimetableParser.Entry> entries,
                                 int wk, int io) {
        timetableRows.removeAllViews();
        String head = info.name + (info.name != null && info.name.endsWith("역") ? "" : "역")
                + " · " + TimetableApi.weekLabel(wk) + " " + TimetableApi.directionLabel(io);
        if (sc != null && !sc.stationCd.isEmpty()) {
            head += " · 역코드 " + sc.stationCd + (sc.lineNum.isEmpty() ? "" : " (" + sc.lineNum + ")");
        }
        if (entries == null || entries.isEmpty()) {
            timetableStatus.setText(head + "\n표시할 열차 시각이 없습니다.");
            return;
        }
        int nowMin = TimetableApi.nowMinutes(Calendar.getInstance());
        List<TimetableParser.Entry> up = TimetableParser.upcoming(entries, nowMin, 8);
        String summary = TimetableParser.summary(entries);
        timetableSummary.setText(summary);
        if (up.isEmpty()) {
            timetableStatus.setText(head + "\n지금(" + TimetableParser.hhmm(nowMin) + ") 이후 오늘 남은 열차가 없습니다.");
            return;
        }
        timetableStatus.setText(head + "\n지금(" + TimetableParser.hhmm(nowMin) + ") 이후 다가오는 열차 " + up.size()
                + "편" + (entries.size() > up.size() ? " (전체 " + entries.size() + "편 중)" : ""));
        for (TimetableParser.Entry e : up) {
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(4), 0, dp(4));

            TextView time = new TextView(host);
            time.setText(e.hhmm());
            time.setTextColor(color(R.color.accent2));
            time.setTextSize(14f);
            time.setTypeface(null, Typeface.BOLD);
            time.setMinWidth(dp(56));
            row.addView(time);

            TextView txt = new TextView(host);
            StringBuilder sb = new StringBuilder();
            String dir = e.directionLabel();
            if (!dir.isEmpty()) sb.append(dir);
            if (e.isExpressLike()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("급행");
            }
            if (!e.trainNo.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("열차 ").append(e.trainNo);
            }
            txt.setText(sb.length() == 0 ? "일반" : sb.toString());
            txt.setTextColor(color(R.color.text_primary));
            txt.setTextSize(13f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = dp(8);
            txt.setLayoutParams(lp);
            row.addView(txt);

            timetableRows.addView(row);
        }
    }
}
