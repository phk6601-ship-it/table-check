package kr.gangbuk.tabletcheck;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 시험용: 모든 기록은 이 태블릿 안(SharedPreferences)에만 저장한다. */
final class Store {
    private static final int MAX_LINES = 60;

    private Store() {}

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("tc", Context.MODE_PRIVATE);
    }

    static synchronized void log(Context c, String msg) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date());
        String old = p(c).getString("log", "");
        String s = t + "  " + msg + (old.isEmpty() ? "" : "\n" + old);
        String[] lines = s.split("\n");
        if (lines.length > MAX_LINES) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < MAX_LINES; i++) {
                if (i > 0) b.append('\n');
                b.append(lines[i]);
            }
            s = b.toString();
        }
        p(c).edit().putString("log", s).apply();
    }

    static String log(Context c) { return p(c).getString("log", ""); }

    static void clear(Context c) { p(c).edit().remove("log").remove("now").apply(); }

    static boolean blockOn(Context c) { return p(c).getBoolean("block", false); }

    static void setBlock(Context c, boolean on) { p(c).edit().putBoolean("block", on).apply(); }

    static void setNow(Context c, String s) { p(c).edit().putString("now", s).apply(); }

    static String now(Context c) { return p(c).getString("now", ""); }

    static String label(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}
