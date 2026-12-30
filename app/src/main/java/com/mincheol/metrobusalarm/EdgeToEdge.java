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
 */
public final class EdgeToEdge {
    private EdgeToEdge() {
    }

    /** edge-to-edge 배치 + 다크 배경에 맞는 흰색 상태바/내비게이션 아이콘 명시. */
    public static void setUp(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        WindowCompat.setDecorFitsSystemWindows(activity.getWindow(), false);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(
                activity.getWindow(), activity.getWindow().getDecorView());
        if (c != null) {
            c.setAppearanceLightStatusBars(false);    // 다크 배경 → 밝은(흰색) 상태바 아이콘
            c.setAppearanceLightNavigationBars(false); // 다크 배경 → 밝은(흰색) 내비게이션 아이콘
        }
    }

    /** 루트 뷰의 기존 패딩에 상태바·내비게이션바·컷아웃 인셋을 더한다. */
    public static void applySystemBarPadding(final View root) {
        if (root == null) return;
        final int baseLeft = root.getPaddingLeft();
        final int baseTop = root.getPaddingTop();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, new OnApplyWindowInsetsListener() {
            @Override
            public WindowInsetsCompat onApplyWindowInsets(View v, WindowInsetsCompat insets) {
                Insets bars = insets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(baseLeft + bars.left, baseTop + bars.top,
                        baseRight + bars.right, baseBottom + bars.bottom);
                return insets;
            }
        });
        ViewCompat.requestApplyInsets(root);
    }
}
