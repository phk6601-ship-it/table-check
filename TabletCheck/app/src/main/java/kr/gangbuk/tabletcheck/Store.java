package kr.gangbuk.tabletcheck;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 태블릿 안 저장소: 학생 등록 정보, 로그인 토큰, 최근 기록. */
final class Store {
    private static final int MAX_LINES = 80;

    private Store() {}

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("tc", Context.MODE_PRIVATE);
    }

    // ───── 학생 등록 ─────
    static boolean registered(Context c) { return !p(c).getString("cls", "").isEmpty(); }
    static String cls(Context c) { return p(c).getString("cls", ""); }
    static String num(Context c) { return p(c).getString("numS", ""); }
    static String name(Context c) { return p(c).getString("name", ""); }
    static String hash(Context c) { return p(c).getString("hash", ""); }

    static void setStudent(Context c, String cls, String num, String name, String hash) {
        p(c).edit().putString("cls", cls).putString("numS", num).putString("name", name).putString("hash", hash).apply();
    }

    static void clearStudent(Context c) {
        p(c).edit().remove("cls").remove("numS").remove("name").remove("hash").apply();
    }

    static String who(Context c) {
        if (!registered(c)) return "(아직 등록 안 됨)";
        return Cfg.GRADE + "학년 " + cls(c) + "반 " + num(c) + "번 " + name(c);
    }

    // ───── 로그인 토큰 (익명 로그인) ─────
    static String uid(Context c) { return p(c).getString("uid", null); }
    static String idToken(Context c) { return p(c).getString("idToken", null); }
    static String refreshToken(Context c) { return p(c).getString("refreshToken", null); }
    static long tokenExp(Context c) { return p(c).getLong("tokenExp", 0); }

    static void setTokens(Context c, String uid, String idToken, String refresh, long exp) {
        String old = uid(c);
        SharedPreferences.Editor e = p(c).edit()
                .putString("uid", uid).putString("idToken", idToken)
                .putString("refreshToken", refresh).putLong("tokenExp", exp);
        if (old != null && !old.equals(uid)) e.putBoolean("uidChanged", true);
        e.apply();
    }

    static void clearIdToken(Context c) { p(c).edit().remove("idToken").putLong("tokenExp", 0).apply(); }
    static boolean uidChanged(Context c) { return p(c).getBoolean("uidChanged", false); }
    static void clearUidChanged(Context c) { p(c).edit().remove("uidChanged").apply(); }

    // ───── 최근 기록 (태블릿 안에서만 보는 용도) ─────
    static synchronized void log(Context c, String msg) {
        String t = new SimpleDateFormat("MM/dd HH:mm:ss", Locale.KOREA).format(new Date());
        String old = p(c).getString("log", "");
        String s = t + "  " + msg + (old.isEmpty() ? "" : "\n" + old);
        String[] lines = s.split("\n");
        if (lines.length > MAX_LINES) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < MAX_LINES; i++) { if (i > 0) b.append('\n'); b.append(lines[i]); }
            s = b.toString();
        }
        p(c).edit().putString("log", s).apply();
    }

    static String log(Context c) { return p(c).getString("log", ""); }

    // ───── 도구 ─────
    static String label(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format(Locale.ROOT, "%02x", x));
            return b.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 명단 확인용: 공백 제거한 이름. 선생님 웹 화면과 같은 규칙. */
    static String norm(String name) { return name == null ? "" : name.replaceAll("\\s+", ""); }

    static String rosterHash(String cls, String num, String name) {
        return sha256(cls + "|" + num + "|" + norm(name));
    }

    static String version(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    /** 선생님 메뉴 비밀번호(해시)를 태블릿에 받아 둔 값 — 인터넷이 끊겨도 기본 비밀번호로 열리지 않게 */
    static String pinHash(Context c) { return p(c).getString("pinHash", null); }

    static void setPinHash(Context c, String h) { if (h != null && !h.isEmpty()) p(c).edit().putString("pinHash", h).apply(); }
}
