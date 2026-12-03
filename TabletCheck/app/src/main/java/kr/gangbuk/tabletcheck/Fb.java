package kr.gangbuk.tabletcheck;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Firebase REST 클라이언트 (익명 로그인 + Realtime Database).
 * 계속 연결해 두지 않고 필요할 때만 요청하므로, 무료 요금제의 '동시 접속 100명' 제한에 걸리지 않는다.
 */
final class Fb {
    private Fb() {}

    static final class HttpErr extends IOException {
        final int code;
        HttpErr(int code, String msg) { super("HTTP " + code + " " + msg); this.code = code; }
    }

    private static final Object LOCK = new Object();

    static String http(String method, String url, String body, String contentType) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        if ("PATCH".equals(method)) {
            c.setRequestMethod("POST");
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH");
        } else {
            c.setRequestMethod(method);
        }
        if (body != null) {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", contentType);
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = c.getOutputStream()) { o.write(b); }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String resp = in == null ? "" : readAll(in);
        c.disconnect();
        if (code >= 400) throw new HttpErr(code, resp.length() > 200 ? resp.substring(0, 200) : resp);
        return resp;
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        in.close();
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 유효한 로그인 토큰. 필요하면 새로 고치고, 처음이면 익명 계정을 만든다. */
    static String token(Context ctx) throws IOException {
        synchronized (LOCK) {
            String t = Store.idToken(ctx);
            if (t != null && System.currentTimeMillis() < Store.tokenExp(ctx) - 120_000) return t;
            String rt = Store.refreshToken(ctx);
            if (rt != null) {
                try {
                    String r = http("POST", "https://securetoken.googleapis.com/v1/token?key=" + Cfg.API_KEY,
                            "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(rt, "UTF-8"),
                            "application/x-www-form-urlencoded");
                    JSONObject j = new JSONObject(r);
                    Store.setTokens(ctx, j.getString("user_id"), j.getString("id_token"), j.getString("refresh_token"),
                            System.currentTimeMillis() + Long.parseLong(j.getString("expires_in")) * 1000);
                    return Store.idToken(ctx);
                } catch (HttpErr e) {
                    if (e.code != 400) throw e;   // 네트워크 문제면 계정을 새로 만들지 않는다
                } catch (JSONException e) {
                    throw new IOException(e);
                }
            }
            try {
                String r = http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=" + Cfg.API_KEY,
                        "{\"returnSecureToken\":true}", "application/json");
                JSONObject j = new JSONObject(r);
                Store.setTokens(ctx, j.getString("localId"), j.getString("idToken"), j.getString("refreshToken"),
                        System.currentTimeMillis() + Long.parseLong(j.getString("expiresIn")) * 1000);
                return Store.idToken(ctx);
            } catch (JSONException e) {
                throw new IOException(e);
            }
        }
    }

    /** Realtime Database REST 요청. path 예: "classes/3/session" */
    static String db(Context ctx, String method, String path, String json) throws IOException {
        for (int attempt = 0; attempt < 2; attempt++) {
            String url = Cfg.DB_URL + "/" + path + ".json?auth=" + token(ctx);
            try {
                return http(method, url, json, "application/json");
            } catch (HttpErr e) {
                if (e.code == 401 && attempt == 0) { Store.clearIdToken(ctx); continue; }
                throw e;
            }
        }
        throw new IOException("로그인 실패");
    }

    static JSONObject getObj(Context ctx, String path) throws IOException {
        String r = db(ctx, "GET", path, null);
        try {
            Object v = new JSONTokener(r).nextValue();
            return v instanceof JSONObject ? (JSONObject) v : null;
        } catch (JSONException e) {
            return null;
        }
    }

    static String getString(Context ctx, String path) throws IOException {
        String r = db(ctx, "GET", path, null);
        try {
            Object v = new JSONTokener(r).nextValue();
            return (v == null || v == JSONObject.NULL) ? null : String.valueOf(v);
        } catch (JSONException e) {
            return null;
        }
    }

    static JSONObject serverTs() {
        try { return new JSONObject().put(".sv", "timestamp"); } catch (JSONException e) { return new JSONObject(); }
    }
}
