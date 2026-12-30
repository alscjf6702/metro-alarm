package com.mincheol.metrobusalarm;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.mincheol.metrobusalarm.core.MapFocusWindow;
import com.mincheol.metrobusalarm.data.SubwayRepository;
import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.RoutePlan;
import com.mincheol.metrobusalarm.model.StopPoint;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * v2.3: 인터랙티브 수도권 지하철 전체 노선도 (커스텀 Canvas 뷰).
 *
 * - 보유 중인 25개 노선 · 656역 좌표(subway_data.json)를 등 Wolf(등장) 투영해 다크 테마로 그린다.
 * - 핀치 줌 + 드래그 이동 + 탭한 역 표시.
 * - 현재 내 경로(구간·환승역·도착역)를 밝게 하이라이트.
 * - 내 열차 위치를 펄스 애니메이션 마커 + 어두운 둥근 배경 필(pill) '내 열차' 라벨로 표시.
 * - 내 열차(현재 역) 주변 약 5~8개 역이 한눈에 들어오는 초기 줌 레벨로 자동 포커스(MapFocusWindow).
 * - 역명 라벨은 서로 겹치지 않게 충돌 검사 후 그리고, 내 열차 마커/라벨 영역과도 겹치지 않게 한다.
 * - 정적 지도는 Bitmap 캐시로 그려 펄스 애니메이션 중에도 가볍게 동작한다.
 */
public class MetroMapView extends View {

    public interface OnStationTapListener {
        void onStationTap(SubwayRepository.StationInfo info);
    }

    private static final double REF_LAT = 37.55;
    private static final double REF_LNG = 126.95;
    private static final double M_PER_DEG_LAT = 110540.0;
    private static final double M_PER_DEG_LNG = 111320.0 * Math.cos(Math.toRadians(REF_LAT));

    private SubwayRepository repo;
    private final Map<String, float[]> world = new HashMap<>(); // station name → [xMeters, yMeters]
    private float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;

    // 화면 변환: px = world * scale + tx
    private float scale = 1f, fitScale = 1f, tx = 0f, ty = 0f;
    private boolean fitted = false;

    // 표시 상태
    private String lineFilter = null; // null=전체, "MINE"=내 노선, 그 외 lineId
    private RoutePlan plan = null;
    private int curLeg = -1;
    private int curStop = -1;
    private String planSig = "";
    private final Set<String> mineLineIds = new HashSet<>();
    private final Set<String> routeStationNames = new HashSet<>();
    private float planMinX = Float.MAX_VALUE, planMinY = Float.MAX_VALUE, planMaxX = -Float.MAX_VALUE, planMaxY = -Float.MAX_VALUE;

    // 내 열차 마커
    private boolean hasTrain = false;
    private float trainWorldX = 0f, trainWorldY = 0f;
    private String trainLabel = "내 열차";

    // v2.3: 자동 포커스(내 열차 주변 5~8개 역) — 사용자가 드래그/줌/전체보기 하면 해제, '내 열차로 포커스'로 다시 켜짐
    private boolean autoFollow = true;
    private boolean autoFocusPending = false;

    // v2.3: 라벨 충돌 방지용 배치 사각형
    private final List<RectF> placedLabels = new ArrayList<>();

    private OnStationTapListener stationTapListener;

    // 그리기 도구
    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pPulse = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pMarker = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pPlanHalo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pChip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pChipStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private float density = 1f;
    private Bitmap cache;
    private boolean cacheDirty = true;
    private boolean pulsing = false;

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    public MetroMapView(Context context) {
        super(context);
        init(context);
    }

    public MetroMapView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public MetroMapView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private float dp(float v) {
        return v * density;
    }

    private static int parseColor(String hex, int fallback) {
        try {
            return Color.parseColor(hex);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((Math.max(0, Math.min(255, alpha))) << 24);
    }

    private void init(Context context) {
        density = getResources().getDisplayMetrics().density;
        repo = SubwayRepository.get(context);
        setClickable(true);
        setFocusable(true);

        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeCap(Paint.Cap.ROUND);
        pLine.setStrokeJoin(Paint.Join.ROUND);
        pLine.setFilterBitmap(true);
        pPlanHalo.setStyle(Paint.Style.STROKE);
        pPlanHalo.setStrokeCap(Paint.Cap.ROUND);
        pPlanHalo.setStrokeJoin(Paint.Join.ROUND);
        pText.setColor(0xFFEAF1FF);
        pText.setFakeBoldText(true);
        pText.setShadowLayer(3f, 0f, 0f, 0xCC02060F);
        pChip.setStyle(Paint.Style.FILL);
        pChip.setColor(0xF20A0F1E);
        pChipStroke.setStyle(Paint.Style.STROKE);
        pChipStroke.setStrokeWidth(dp(1.2f));
        pChipStroke.setColor(0xFFFFB020);

        for (SubwayRepository.StationInfo si : repo.getAllStations()) {
            if (si.lat == 0.0 && si.lng == 0.0) continue;
            float x = (float) ((si.lng - REF_LNG) * M_PER_DEG_LNG);
            float y = (float) (-(si.lat - REF_LAT) * M_PER_DEG_LAT);
            world.put(si.name, new float[]{x, y});
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
        }

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                if (!Float.isFinite(factor) || factor <= 0f) return true;
                autoFollow = false; // 사용자가 직접 확대/축소하면 자동 포커스 해제
                float newScale = clampScale(scale * factor);
                float applied = newScale / scale;
                float fx = detector.getFocusX();
                float fy = detector.getFocusY();
                tx = fx - (fx - tx) * applied;
                ty = fy - (fy - ty) * applied;
                scale = newScale;
                clampPan();
                markDirty();
                return true;
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (scaleDetector.isInProgress()) return false;
                autoFollow = false; // 사용자가 드래그하면 자동 포커스 해제
                tx -= distanceX;
                ty -= distanceY;
                clampPan();
                markDirty();
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                handleTap(e.getX(), e.getY());
                return true;
            }
        });
    }

    public void setStationTapListener(OnStationTapListener l) {
        this.stationTapListener = l;
    }

    private float clampScale(float s) {
        float min = fitScale * 0.65f;
        float max = Math.max(fitScale * 14f, min + 1f);
        return Math.max(min, Math.min(max, s));
    }

    private void clampPan() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float margin = dp(48);
        float left = minX * scale + tx;
        float right = maxX * scale + tx;
        float top = minY * scale + ty;
        float bottom = maxY * scale + ty;
        if (right < margin) tx += margin - right;
        if (left > w - margin) tx -= left - (w - margin);
        if (bottom < margin) ty += margin - bottom;
        if (top > h - margin) ty -= top - (h - margin);
    }

    private void markDirty() {
        cacheDirty = true;
        invalidate();
    }

    @SuppressWarnings("unused")
    private boolean isAutoFollow() {
        return autoFollow;
    }

    /** 전체 노선이 화면에 들어오도록 초기화. (사용자가 '전체 보기'를 누른 것과 같아 자동 포커스는 해제) */
    public void resetFit() {
        autoFollow = false;
        applyFit();
    }

    private void applyFit() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) {
            fitted = false;
            return;
        }
        float ww = Math.max(1f, maxX - minX);
        float wh = Math.max(1f, maxY - minY);
        fitScale = Math.min(w / ww, h / wh) * 0.90f;
        scale = fitScale;
        tx = (w - (minX + maxX) * scale) / 2f;
        ty = (h - (minY + maxY) * scale) / 2f;
        fitted = true;
        markDirty();
    }

    public void setLineFilter(String filter) {
        if (filter == null ? lineFilter == null : filter.equals(lineFilter)) return;
        lineFilter = filter;
        markDirty();
    }

    public String getLineFilter() {
        return lineFilter;
    }

    /** 내 경로 하이라이트 갱신. curLeg/curStop은 진행 중이 아니면 -1. */
    public void setPlan(RoutePlan p, int legIndex, int stopIndex) {
        StringBuilder sb = new StringBuilder();
        if (p != null) {
            sb.append(System.identityHashCode(p)).append(':').append(p.legs.size());
            for (RouteLeg l : p.legs) {
                sb.append('|').append(l.lineId).append(',').append(l.fromName).append(',')
                        .append(l.toName).append(',').append(l.stops.size());
            }
        } else {
            sb.append("none");
        }
        sb.append('#').append(legIndex).append('#').append(stopIndex);
        String sig = sb.toString();
        if (sig.equals(planSig)) return;
        planSig = sig;
        plan = p;
        curLeg = legIndex;
        curStop = stopIndex;
        mineLineIds.clear();
        routeStationNames.clear();
        planMinX = planMinY = Float.MAX_VALUE;
        planMaxX = planMaxY = -Float.MAX_VALUE;
        if (p != null) {
            for (RouteLeg l : p.legs) {
                if (!l.isBus() && l.lineId != null && !l.lineId.isEmpty()) mineLineIds.add(l.lineId);
                for (StopPoint sp : l.stops) {
                    routeStationNames.add(sp.name);
                    float[] wpt = world.get(sp.name);
                    if (wpt != null) {
                        if (wpt[0] < planMinX) planMinX = wpt[0];
                        if (wpt[1] < planMinY) planMinY = wpt[1];
                        if (wpt[0] > planMaxX) planMaxX = wpt[0];
                        if (wpt[1] > planMaxY) planMaxY = wpt[1];
                    }
                }
            }
        }
        // v2.3: 경로/현재 역이 바뀌면 자동 포커스 예약 (내 열차 주변 5~8개 역)
        if (autoFollow && p != null && !p.legs.isEmpty()) {
            autoFocusPending = true;
            if (getWidth() > 0 && getHeight() > 0) performAutoFocus();
        }
        markDirty();
    }

    /** 내 열차 마커 위치 설정 (노선도 위 펄스 마커). active=false면 마커 숨김. */
    public void setMyTrain(boolean active, double lat, double lng, String label) {
        boolean changed = active != hasTrain;
        if (active) {
            float x = (float) ((lng - REF_LNG) * M_PER_DEG_LNG);
            float y = (float) (-(lat - REF_LAT) * M_PER_DEG_LAT);
            if (Math.abs(x - trainWorldX) > 0.5f || Math.abs(y - trainWorldY) > 0.5f) changed = true;
            trainWorldX = x;
            trainWorldY = y;
            if (label != null && !label.isEmpty()) trainLabel = label;
            if (!hasTrain) {
                // 내 열차가 처음 표시되면 현재 역 주변으로 자동 포커스
                if (autoFollow) {
                    autoFocusPending = true;
                    if (getWidth() > 0 && getHeight() > 0) performAutoFocus();
                }
            }
        }
        hasTrain = active;
        pulsing = active;
        if (changed) invalidate();
    }

    /** 내 열차(마커)로 포커스. 현재 역 주변 약 5~8개 역이 한눈에 들어오는 줌. 자동 포커스도 다시 켠다. */
    public void focusOnMyTrain() {
        autoFollow = true;
        autoFocusPending = true;
        performAutoFocus();
    }

    public void focusOnPlan() {
        autoFollow = true;
        autoFocusPending = true;
        performAutoFocus();
    }

    private void performAutoFocus() {
        if (getWidth() == 0 || getHeight() == 0) {
            autoFocusPending = true;
            return;
        }
        autoFocusPending = false;
        if (plan == null || plan.legs.isEmpty()) {
            applyFit();
            return;
        }
        int li = (curLeg >= 0 && curLeg < plan.legs.size()) ? curLeg : 0;
        RouteLeg leg = plan.legs.get(li);
        if (leg == null || leg.stops == null || leg.stops.isEmpty()) {
            if (!fitted) applyFit();
            return;
        }
        int center = curLeg >= 0 ? Math.max(0, Math.min(leg.stops.size() - 1, curStop)) : 0;
        focusOnLegWindow(leg, center);
    }

    /** 구간의 center 역 주변 MapFocusWindow 범위(약 5~8개 역)에 맞춰 줌·중앙을 자동 조정. */
    private void focusOnLegWindow(RouteLeg leg, int centerIdx) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        if (fitScale <= 0f) {
            applyFit();
            if (fitScale <= 0f) return;
        }
        int[] range = MapFocusWindow.range(centerIdx, leg.stops.size());
        float bx0 = Float.MAX_VALUE, by0 = Float.MAX_VALUE, bx1 = -Float.MAX_VALUE, by1 = -Float.MAX_VALUE;
        boolean any = false;
        for (int i = range[0]; i <= range[1]; i++) {
            float[] wp = worldOf(leg.stops.get(i));
            if (wp == null) continue;
            any = true;
            if (wp[0] < bx0) bx0 = wp[0];
            if (wp[1] < by0) by0 = wp[1];
            if (wp[0] > bx1) bx1 = wp[0];
            if (wp[1] > by1) by1 = wp[1];
        }
        if (hasTrain) {
            any = true;
            if (trainWorldX < bx0) bx0 = trainWorldX;
            if (trainWorldY < by0) by0 = trainWorldY;
            if (trainWorldX > bx1) bx1 = trainWorldX;
            if (trainWorldY > by1) by1 = trainWorldY;
        }
        if (!any) {
            applyFit();
            return;
        }
        float bw = Math.max(1f, bx1 - bx0);
        float bh = Math.max(1f, by1 - by0);
        float target = Math.min(w / bw, h / bh) * 0.72f;
        float maxScale = Math.max(fitScale * 9f, fitScale + 1f);
        float minScale = fitScale * 1.15f;
        scale = Math.max(minScale, Math.min(maxScale, target));
        tx = w / 2f - ((bx0 + bx1) / 2f) * scale;
        ty = h / 2f - ((by0 + by1) / 2f) * scale;
        clampPan();
        markDirty();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            if (cache != null) {
                cache.recycle();
                cache = null;
            }
            if (!fitted) applyFit();
            else markDirty();
            if (autoFocusPending) performAutoFocus();
            else if (autoFollow && plan != null) performAutoFocus();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (cache != null) {
            cache.recycle();
            cache = null;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            performClick();
        }
        return true;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    private float[] worldOf(StopPoint sp) {
        if (sp == null) return null;
        float[] wp = world.get(sp.name);
        if (wp != null) return wp;
        if (sp.lat == 0.0 && sp.lng == 0.0) return null;
        return new float[]{(float) ((sp.lng - REF_LNG) * M_PER_DEG_LNG), (float) (-(sp.lat - REF_LAT) * M_PER_DEG_LAT)};
    }

    private void handleTap(float px, float py) {
        if (repo == null) return;
        SubwayRepository.StationInfo best = null;
        float bestD2 = dp(26) * dp(26);
        for (SubwayRepository.StationInfo si : repo.getAllStations()) {
            float[] w = world.get(si.name);
            if (w == null) continue;
            float sx = w[0] * scale + tx;
            float sy = w[1] * scale + ty;
            float dx = sx - px, dy = sy - py;
            float d2 = dx * dx + dy * dy;
            if (d2 < bestD2) {
                bestD2 = d2;
                best = si;
            }
        }
        if (best != null) {
            if (stationTapListener != null) stationTapListener.onStationTap(best);
        } else if (stationTapListener != null) {
            stationTapListener.onStationTap(null);
        }
    }

    // ==================== 그리기 ====================

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        if (cache == null || cache.getWidth() != w || cache.getHeight() != h) {
            if (cache != null) cache.recycle();
            cache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            cacheDirty = true;
        }
        if (cacheDirty) {
            Canvas cc = new Canvas(cache);
            drawBase(cc);
            cacheDirty = false;
        }
        canvas.drawBitmap(cache, 0f, 0f, null);

        if (hasTrain) {
            drawTrainMarker(canvas);
            // 펄스 애니메이션 (약 20fps)
            postInvalidateDelayed(50L);
        }
    }

    private boolean isFilterSingleLine() {
        return lineFilter != null && !"MINE".equals(lineFilter) && !"ALL".equals(lineFilter);
    }

    private int lineAlpha(String lineId) {
        if (isFilterSingleLine()) {
            return lineId.equals(lineFilter) ? 0xFF : 0x20;
        }
        if ("MINE".equals(lineFilter)) {
            return mineLineIds.contains(lineId) ? 0xFF : 0x16;
        }
        return mineLineIds.contains(lineId) ? 0xDD : 0x70;
    }

    private void drawBase(Canvas c) {
        c.drawColor(0xFF070B16);
        float zoomRel = fitScale > 0 ? scale / fitScale : 1f;

        // 1) 노선 폴리라인
        for (SubwayRepository.LineInfo li : repo.getLines().values()) {
            int alpha = lineAlpha(li.id);
            int color = withAlpha(parseColor(li.color, 0xFF3D7BFF), alpha);
            boolean mine = mineLineIds.contains(li.id);
            pLine.setColor(color);
            pLine.setStrokeWidth(dp(mine ? 3.4f : 2.0f) * (isFilterSingleLine() && li.id.equals(lineFilter) ? 1.6f : 1f));
            for (List<String> branch : li.branches) {
                path.reset();
                boolean started = false;
                for (String name : branch) {
                    float[] wp = world.get(name);
                    if (wp == null) continue;
                    float sx = wp[0] * scale + tx;
                    float sy = wp[1] * scale + ty;
                    if (!started) {
                        path.moveTo(sx, sy);
                        started = true;
                    } else {
                        path.lineTo(sx, sy);
                    }
                }
                if (started) c.drawPath(path, pLine);
            }
        }

        // 2) 역 점 (노선 필터에 따라)
        for (SubwayRepository.StationInfo si : repo.getAllStations()) {
            float[] wp = world.get(si.name);
            if (wp == null) continue;
            int alpha;
            if (isFilterSingleLine()) {
                if (!si.lineIds.contains(lineFilter)) continue;
                alpha = 0xFF;
            } else if ("MINE".equals(lineFilter)) {
                if (!sharesMineLine(si)) continue;
                alpha = 0xFF;
            } else {
                alpha = sharesMineLine(si) ? 0xFF : 0xAA;
            }
            float sx = wp[0] * scale + tx;
            float sy = wp[1] * scale + ty;
            if (sx < -dp(10) || sy < -dp(10) || sx > getWidth() + dp(10) || sy > getHeight() + dp(10)) continue;
            int col = 0xFFDCE6FF;
            SubwayRepository.LineInfo pl = repo.primaryLineOf(si.name);
            if (pl != null) col = parseColor(pl.color, 0xFFDCE6FF);
            pDot.setColor(withAlpha(lighten(col), alpha));
            pDot.setStyle(Paint.Style.FILL);
            c.drawCircle(sx, sy, dp(zoomRel >= 2.4f ? 2.8f : 2.1f), pDot);
        }

        // v2.3: 라벨 충돌 방지 — 내 열차 마커/칩·이미 그린 라벨과 겹치는 글자는 그리지 않는다.
        placedLabels.clear();
        RectF trainExclude = null;
        if (hasTrain) {
            float msx = trainWorldX * scale + tx;
            float msy = trainWorldY * scale + ty;
            trainExclude = trainChipRect(msx, msy);
            trainExclude.union(msx - dp(13f), msy - dp(13f), msx + dp(13f), msy + dp(13f));
        }

        // 3) 내 경로 하이라이트 + 경로 라벨 (중요 라벨을 먼저 배치)
        if (plan != null && !plan.legs.isEmpty()) {
            for (int li = 0; li < plan.legs.size(); li++) {
                RouteLeg leg = plan.legs.get(li);
                boolean current = curLeg < 0 || li == curLeg;
                int baseColor = parseColor(leg.lineColor, 0xFF3D7BFF);
                if (leg.isBus()) baseColor = 0xFF43A047;
                // 밝은 외곽(어두운 테두리) + 선
                pPlanHalo.setColor(0xCC070B16);
                pPlanHalo.setStrokeWidth(dp(current ? 8.5f : 6.5f));
                drawLegPath(c, leg, pPlanHalo);
                pLine.setColor(withAlpha(lighten(baseColor), current ? 0xFF : 0xCC));
                pLine.setStrokeWidth(dp(current ? 5.2f : 3.8f));
                drawLegPath(c, leg, pLine);
            }
            // 경로 역 점
            for (int li = 0; li < plan.legs.size(); li++) {
                RouteLeg leg = plan.legs.get(li);
                boolean current = li == curLeg;
                for (int si = 0; si < leg.stops.size(); si++) {
                    StopPoint sp = leg.stops.get(si);
                    float[] wp = worldOf(sp);
                    if (wp == null) continue;
                    float sx = wp[0] * scale + tx;
                    float sy = wp[1] * scale + ty;
                    boolean endpoint = si == 0 || si == leg.stops.size() - 1;
                    boolean isCur = current && si == curStop;
                    pDot.setStyle(Paint.Style.FILL);
                    pDot.setColor(isCur ? 0xFFFFB020 : (endpoint ? 0xFFFFFFFF : 0xFFDCE6FF));
                    c.drawCircle(sx, sy, dp(isCur ? 5.2f : (endpoint ? 4.4f : 2.8f)), pDot);
                    if (isCur || endpoint) {
                        pDot.setStyle(Paint.Style.STROKE);
                        pDot.setStrokeWidth(dp(1.6f));
                        pDot.setColor(0xFF0A0F1E);
                        c.drawCircle(sx, sy, dp(isCur ? 6.6f : 5.4f), pDot);
                        pDot.setStyle(Paint.Style.FILL);
                    }
                }
            }
            // 구간 출발/환승/도착역 이름 (겹치면 건너뜀)
            pText.setFakeBoldText(true);
            pText.setTextSize(dp(11.5f));
            Set<String> labeled = new HashSet<>();
            for (int li = 0; li < plan.legs.size(); li++) {
                RouteLeg leg = plan.legs.get(li);
                boolean current = li == curLeg;
                drawStopLabel(c, leg, 0, 0xFFFFFFFF, labeled, current ? 12f : 10.5f, trainExclude);
                drawStopLabel(c, leg, leg.stops.size() - 1, 0xFFFFFFFF, labeled, current ? 12f : 10.5f, trainExclude);
                if (current && curStop >= 0 && curStop < leg.stops.size()) {
                    drawStopLabel(c, leg, curStop, 0xFFFFB020, labeled, 12.5f, trainExclude);
                }
            }
        }

        // 4) 확대 시 전체 역 이름 (충돌 시 건너뜀 — 내 열차 칩/경로 라벨과 겹치지 않게)
        if (zoomRel >= 2.2f) {
            pText.setTextSize(dp(9.5f));
            pText.setColor(0xCCDCE6FF);
            pText.setFakeBoldText(false);
            for (SubwayRepository.StationInfo si : repo.getAllStations()) {
                float[] wp = world.get(si.name);
                if (wp == null) continue;
                float sx = wp[0] * scale + tx;
                float sy = wp[1] * scale + ty;
                if (sx < -dp(40) || sy < -dp(20) || sx > getWidth() + dp(40) || sy > getHeight() + dp(20)) continue;
                float tw = pText.measureText(si.name);
                RectF r = new RectF(sx + dp(4), sy - dp(13), sx + dp(4) + tw + dp(2), sy + dp(2));
                if (trainExclude != null && RectF.intersects(r, trainExclude)) continue;
                if (overlapsPlaced(r)) continue;
                placedLabels.add(r);
                c.drawText(si.name, sx + dp(4), sy - dp(3), pText);
            }
        }
    }

    private boolean overlapsPlaced(RectF r) {
        for (int i = 0; i < placedLabels.size(); i++) {
            if (RectF.intersects(r, placedLabels.get(i))) return true;
        }
        return false;
    }

    private boolean sharesMineLine(SubwayRepository.StationInfo si) {
        if (mineLineIds.isEmpty()) return false;
        for (String lid : si.lineIds) {
            if (mineLineIds.contains(lid)) return true;
        }
        return false;
    }

    private void drawLegPath(Canvas c, RouteLeg leg, Paint paint) {
        if (leg.stops == null || leg.stops.size() < 2) return;
        path.reset();
        boolean started = false;
        for (StopPoint sp : leg.stops) {
            float[] wp = worldOf(sp);
            if (wp == null) continue;
            float sx = wp[0] * scale + tx;
            float sy = wp[1] * scale + ty;
            if (!started) {
                path.moveTo(sx, sy);
                started = true;
            } else {
                path.lineTo(sx, sy);
            }
        }
        if (started) c.drawPath(path, paint);
    }

    private void drawStopLabel(Canvas c, RouteLeg leg, int idx, int color, Set<String> labeled, float sizeDp, RectF trainExclude) {
        if (leg.stops == null || idx < 0 || idx >= leg.stops.size()) return;
        StopPoint sp = leg.stops.get(idx);
        String key = sp.name + "@" + color;
        if (!labeled.add(key)) return;
        float[] wp = worldOf(sp);
        if (wp == null) return;
        float sx = wp[0] * scale + tx;
        float sy = wp[1] * scale + ty;
        pText.setColor(color);
        pText.setFakeBoldText(true);
        pText.setTextSize(dp(sizeDp));
        String label = leg.isBus() ? sp.name : (sp.name.endsWith("역") ? sp.name : sp.name + "역");
        float tw = pText.measureText(label);
        RectF r = new RectF(sx + dp(7) - dp(2), sy - dp(6) - dp(sizeDp) - dp(2), sx + dp(7) + tw + dp(2), sy - dp(6) + dp(4));
        if (trainExclude != null && RectF.intersects(r, trainExclude)) return;
        if (overlapsPlaced(r)) return;
        placedLabels.add(r);
        c.drawText(label, sx + dp(7), sy - dp(6), pText);
    }

    private static int lighten(int color) {
        int r = (int) Math.min(255, (Color.red(color) * 0.72 + 255 * 0.28));
        int g = (int) Math.min(255, (Color.green(color) * 0.72 + 255 * 0.28));
        int b = (int) Math.min(255, (Color.blue(color) * 0.72 + 255 * 0.28));
        return Color.rgb(r, g, b);
    }

    /** 내 열차 마커 위(공간이 없으면 아래)에 그리는 둥근 어두운 배경 필의 화면 사각형. */
    private RectF trainChipRect(float sx, float sy) {
        String label = trainLabel == null || trainLabel.isEmpty() ? "내 열차" : trainLabel;
        pText.setTextSize(dp(12f));
        pText.setFakeBoldText(true);
        float tw = pText.measureText(label);
        float chipW = tw + dp(18f);
        float chipH = dp(21f);
        float left = sx - chipW / 2f;
        int w = getWidth();
        if (left < dp(4f)) left = dp(4f);
        if (left + chipW > w - dp(4f)) left = Math.max(dp(4f), w - dp(4f) - chipW);
        float top = sy - dp(16f) - chipH;
        if (top < dp(4f)) top = sy + dp(15f); // 화면 위쪽에 붙으면 마커 아래에 표시
        return new RectF(left, top, left + chipW, top + chipH);
    }

    private void drawTrainMarker(Canvas canvas) {
        float sx = trainWorldX * scale + tx;
        float sy = trainWorldY * scale + ty;
        long uptime = SystemClock.uptimeMillis();
        float phase = (uptime % 1400L) / 1400f;

        // 펄스 링
        float ringR = dp(9f) + phase * dp(24f);
        pPulse.setStyle(Paint.Style.FILL);
        pPulse.setColor(withAlpha(0xFF00C2A8, (int) ((1f - phase) * 150)));
        canvas.drawCircle(sx, sy, ringR, pPulse);

        // 외곽 흰 테두리 + 내 열차 본체
        pMarker.setStyle(Paint.Style.FILL);
        pMarker.setColor(0xFFFFFFFF);
        canvas.drawCircle(sx, sy, dp(10f), pMarker);
        pMarker.setColor(0xFFFFB020);
        canvas.drawCircle(sx, sy, dp(7.5f), pMarker);
        pMarker.setColor(0xFF0A0F1E);
        canvas.drawCircle(sx, sy, dp(2.6f), pMarker);

        // 라벨: 둥근 어두운 배경 필 + 흰색 굵은 글씨, 주변 역명과 겹치지 않게 마커 위쪽으로 띄운다
        String label = trainLabel == null || trainLabel.isEmpty() ? "내 열차" : trainLabel;
        pText.setColor(0xFFFFFFFF);
        pText.setFakeBoldText(true);
        pText.setTextSize(dp(12f));
        float tw = pText.measureText(label);
        RectF box = trainChipRect(sx, sy);
        canvas.drawRoundRect(box, dp(10f), dp(10f), pChip);
        canvas.drawRoundRect(box, dp(10f), dp(10f), pChipStroke);
        float baseline = box.centerY() - (pText.descent() + pText.ascent()) / 2f;
        canvas.drawText(label, box.centerX() - tw / 2f, baseline, pText);
    }
}
