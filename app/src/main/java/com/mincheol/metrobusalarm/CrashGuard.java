package com.mincheol.metrobusalarm;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Build;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v2.4: 실기기에서만 나는 예외를 다음 실행 때 바로 볼 수 있게 하는 최소 안전장치.
 *
 * - 미처리 예외가 발생하면 스택트레이스를 앱 내부 파일(last_crash.txt)에 남기고
 *   원래(시스템) 핸들러로 그대로 넘긴다 → 시스템의 "앱 종료" 동작은 그대로 유지된다.
 * - 다음 실행 때 MainActivity가 그 기록을 읽어 "이전 실행 오류 기록" 다이얼로그(복사 가능)로 보여 주고 파일을 지운다.
 * - 진단용 보조 기능이므로 어떤 단계가 실패해도 앱 동작에 영향을 주지 않도록 전부 try/catch로 감싼다.
 *   (기록 파일에는 API 키 같은 비밀값이 들어가지 않는다 — 스택트레이스와 기기/버전 정보만 저장)
 */
public final class CrashGuard {
    private static final String FILE_NAME = "last_crash.txt";
    private static final int MAX_CHARS = 12000;

    private CrashGuard() {
    }

    /** MainActivity.onCreate 시작 시 1회 호출. 이미 설치돼 있으면 아무것도 하지 않는다. */
    public static void install(Context context) {
        try {
            final Context app = context.getApplicationContext();
            if (Thread.getDefaultUncaughtExceptionHandler() instanceof GuardHandler) return;
            final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new GuardHandler(app, previous));
        } catch (Throwable ignored) {
        }
    }

    private static final class GuardHandler implements Thread.UncaughtExceptionHandler {
        private final Context app;
        private final Thread.UncaughtExceptionHandler previous;

        GuardHandler(Context app, Thread.UncaughtExceptionHandler previous) {
            this.app = app;
            this.previous = previous;
        }

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            try {
                save(app, t, e);
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(t, e);
        }
    }

    private static void save(Context app, Thread t, Throwable e) throws Exception {
        if (app == null || e == null) return;
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        try {
            pw.println("time: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(new Date()));
            pw.println("version: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
            pw.println("device: " + Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
            pw.println("thread: " + (t == null ? "?" : t.getName()));
            e.printStackTrace(pw);
            pw.flush();
            write(app, sw.toString());
        } finally {
            try {
                pw.close();
            } catch (Throwable ignored) {
            }
            try {
                sw.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    private static void write(Context ctx, String text) throws Exception {
        String out = text == null ? "" : text;
        if (out.length() > MAX_CHARS) out = out.substring(0, MAX_CHARS);
        FileOutputStream fos = new FileOutputStream(file(ctx));
        try {
            fos.write(out.getBytes("UTF-8"));
            fos.flush();
        } finally {
            try {
                fos.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 저장된 오류 기록을 읽고 파일을 지운다. 없으면 null. */
    public static String readAndClear(Context ctx) {
        try {
            File f = file(ctx);
            if (!f.isFile() || f.length() <= 0) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            } finally {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            String text = sb.toString().trim();
            return text.isEmpty() ? null : text;
        } catch (Throwable e) {
            return null;
        }
    }

    /** 지난 실행의 오류 기록이 있으면 복사 가능한 다이얼로그로 보여 준다. */
    public static void showLastCrashDialogIfAny(final Activity activity) {
        try {
            if (activity == null || activity.isFinishing()) return;
            final String text = readAndClear(activity);
            if (text == null) return;
            AlertDialog dialog = new AlertDialog.Builder(activity)
                    .setTitle("이전 실행 오류 기록")
                    .setMessage(text)
                    .setPositiveButton("확인", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            d.dismiss();
                        }
                    })
                    .setNegativeButton("복사", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            copy(activity, text);
                            d.dismiss();
                        }
                    })
                    .create();
            dialog.setOnShowListener(new DialogInterface.OnShowListener() {
                @Override
                public void onShow(DialogInterface d) {
                    try {
                        TextView tv = ((AlertDialog) d).findViewById(android.R.id.message);
                        if (tv != null) tv.setTextIsSelectable(true);
                    } catch (Throwable ignored) {
                    }
                }
            });
            dialog.show();
            try {
                TextView tv = dialog.findViewById(android.R.id.message);
                if (tv != null) tv.setTextIsSelectable(true);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static void copy(Context ctx, String text) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", text));
            android.widget.Toast.makeText(ctx, "오류 기록을 클립보드에 복사했습니다", android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }
}
