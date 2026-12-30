package com.mincheol.metrobusalarm.data;

/**
 * API 키 선택 규칙 (순수 자바 · JVM 유닛 테스트 가능).
 * 1) 사용자가 설정 화면에서 직접 입력해 저장한 키가 있으면 그 키를 쓴다.
 * 2) 비어 있으면 빌드 시 환경변수로 주입된 기본 내장 키(BuildConfig)를 쓴다.
 * 3) 둘 다 없으면 빈 문자열 → 앱은 GPS 지오펜스 단독 모드로 동작한다.
 * 어떤 경우에도 키 원문을 화면·로그에 노출하지 않는다.
 */
public final class ApiKeyPolicy {
    private ApiKeyPolicy() {
    }

    public static String resolveKey(String storedKey, String builtInKey) {
        String s = storedKey == null ? "" : storedKey.trim();
        if (!s.isEmpty()) return s;
        return builtInKey == null ? "" : builtInKey.trim();
    }

    /** 사용자가 저장한 키가 없어 빌드 내장 기본 키를 쓰는 중인지. */
    public static boolean usingBuiltIn(String storedKey, String builtInKey) {
        String s = storedKey == null ? "" : storedKey.trim();
        return s.isEmpty() && builtInKey != null && !builtInKey.trim().isEmpty();
    }

    /** 설정 화면 표시용 상태 문구 (키 원문은 절대 포함하지 않는다). */
    public static String statusLabel(String storedKey, String builtInKey) {
        String s = storedKey == null ? "" : storedKey.trim();
        if (!s.isEmpty()) return "직접 입력한 키 사용 중";
        if (builtInKey != null && !builtInKey.trim().isEmpty()) return "기본 내장 키 사용 중 (앱에 내장됨)";
        return "키 없음 · GPS 지오펜스 모드";
    }
}
