package com.mincheol.metrobusalarm;

import android.app.Activity;
import android.view.View;

import androidx.core.graphics.Insets;
import androidx.core.view.OnApplyWindowInsetsListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/**
 * Android 15/16 edge-to-edge 대응 (targetSdk 36).
 * v2.0 버그: 루트 레이아웃이 시스템 바 인셋을 받지 않아 상단 제목·설정 버튼이 상태바(시계·배터리)와
 * 겹쳐 잘렸다. 모든 액티비티 루트에 systemBars + displayCutout 인셋을 기존 패딩에 "더해서" 적용한다
 * (리스너는 절대값이 아니라 원래 XML 패딩 + 인셋으로 계산하므로 반복 호출에도 누적되지 않는다).
 *
 * v2.3: 전체 화면 노선도처럼 기본 가로 패딩을 잠시 0으로 바꿔야 할 때를 위해
 * 기본 패딩 값을 루트 뷰 태그에 보관하고 {@link #updateBasePadding(View, int, int, int, int)}로
 * 바꿀 수 있게 했다. (인셋은 항상 그 위에 더해진다)
 *
 * v2.4 크래시 수정: v2.3은 태그 키로 {@code View.generateViewId()}를 썼는데, 그 값은 상위 바이트가 0인
 * ID(0x00000001~0x00FFFFFF)라서 {@code View.setTag(int, Object)}가
 * "The key must be an application-specific resource id." {@link IllegalArgumentException}을 던져
 * 앱이 실행 즉시 종료됐다. 이제 res/values/ids.xml에 선언한 앱 리소스 ID(0x7f…)를 키로 쓴다.
 */
public final class EdgeToEdge {
    /** View.setTag(int, Object) 키 — 반드시 앱 리소스 ID여야 한다(값이 0x7f…). */
    private static final int BASE_TAG = R.id.tag_edge_base_padding;

    private EdgeToEdge() {
    }

    /** edge-to-edge 배치 + v2.6 크림 라이트 배경에 맞는 어두운 상태바/내비게이션 아이콘 명시. */
    public static void setUp(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        WindowCompat.setDecorFitsSystemWindows(activity.getWindow(), false);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(
                activity.getWindow(), activity.getWindow().getDecorView());
        if (c != null) {
            c.setAppearanceLightStatusBars(true);     // v2.6: 크림 라이트 배경 → 어두운 상태바 아이콘
            c.setAppearanceLightNavigationBars(true); // v2.6: 크림 라이트 배경 → 어두운 내비게이션 아이콘
        }
    }

    /** 루트 뷰의 기존 패딩에 상태바·내비게이션바·컷아웃 인셋을 더한다. */
    public static void applySystemBarPadding(final View root) {
        if (root == null) return;
        final int[] base = new int[]{root.getPaddingLeft(), root.getPaddingTop(),
                root.getPaddingRight(), root.getPaddingBottom()};
        root.setTag(BASE_TAG, base);
        ViewCompat.setOnApplyWindowInsetsListener(root, new OnApplyWindowInsetsListener() {
            @Override
            public WindowInsetsCompat onApplyWindowInsets(View v, WindowInsetsCompat insets) {
                Object raw = v.getTag(BASE_TAG);
                int[] b = raw instanceof int[] ? (int[]) raw : null;
                if (b == null) b = base;
                Insets bars = insets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(b[0] + bars.left, b[1] + bars.top,
                        b[2] + bars.right, b[3] + bars.bottom);
                return insets;
            }
        });
        ViewCompat.requestApplyInsets(root);
    }

    /** 기본 패딩(인셋 제외)을 바꾸고 즉시 다시 적용한다. (예: 전체 화면에서 가로 패딩 0) */
    public static void updateBasePadding(final View root, int left, int top, int right, int bottom) {
        if (root == null) return;
        Object tag = root.getTag(BASE_TAG);
        int[] base;
        if (tag instanceof int[]) {
            base = (int[]) tag;
            base[0] = left;
            base[1] = top;
            base[2] = right;
            base[3] = bottom;
        } else {
            base = new int[]{left, top, right, bottom};
            root.setTag(BASE_TAG, base);
        }
        // 마지막 인셋을 모르더라도 현재 패딩 차이를 유지하기 위해 requestApplyInsets로 리스너를 다시 부른다.
        ViewCompat.requestApplyInsets(root);
    }
}
