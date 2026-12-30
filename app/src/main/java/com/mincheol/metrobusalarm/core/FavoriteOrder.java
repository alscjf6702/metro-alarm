package com.mincheol.metrobusalarm.core;

import java.util.Collections;
import java.util.List;

/**
 * v2.5: 즐겨찾기 순서 이동(▲/▼) 순수 로직.
 * - index와 delta(±1)로 인접 항목과 맞바꾼다.
 * - 맨 위에서 ▲(delta=-1), 맨 아래에서 ▼(delta=+1)는 이동할 수 없다(경계 보호).
 */
public final class FavoriteOrder {
    private FavoriteOrder() {
    }

    public static boolean canMoveUp(int index) {
        return index > 0;
    }

    public static boolean canMoveDown(int index, int size) {
        return index >= 0 && index < size - 1;
    }

    /** index 위치 항목을 delta(보통 -1/+1)만큼 이동. 성공 시 목록을 제자리에서 바꾸고 true. */
    public static <T> boolean swap(List<T> list, int index, int delta) {
        if (list == null) return false;
        int target = index + delta;
        if (index < 0 || index >= list.size() || target < 0 || target >= list.size()) return false;
        if (delta == 0) return false;
        Collections.swap(list, index, target);
        return true;
    }
}
