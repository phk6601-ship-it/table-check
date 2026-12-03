package kr.gangbuk.tabletcheck;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private interface Check { Boolean ok(); }   // null = 확인 중

    private static final class Row {
        final TextView status; final Check check;
        Row(TextView s, Check c) { status = s; check = c; }
    }

    private final List<Row> rows = new ArrayList<>();
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private TextView summary, nowView, logView;
    private Button blockBtn;
    private volatile Boolean netOk = null;

    private final Runnable loop = new Runnable() {
        @Override public void run() { refresh(); h.postDelayed(this, 1000); }
    };

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(40));
        root.setBackgroundColor(0xFFFFFFFF);

        root.addView(text("태블릿 점검 (시험용)", 26, 0xFF111827, true));
        root.addView(text("선생님이 수업 관리 기능을 시험해 보려고 설치한 앱이에요. "
                + "아래 1단계 항목을 모두 ✅로 만든 뒤 선생님께 화면을 보여 주세요.\n"
                + "시험용이라 기록은 이 태블릿 안에만 남고 밖으로 보내지 않아요.", 15, 0xFF4B5563, false));

        summary = text("", 20, 0xFF111827, true);
        summary.setPadding(0, dp(14), 0, dp(6));
        root.addView(summary);

        // ───── 1단계: 권한 ─────
        root.addView(section("1단계 · 권한 켜기"));

        addRow("접근성 서비스",
                "유튜브 감지·차단, 사이트 주소 확인, 잠금 화면에 필요해요.\n설정에서 [설치된 앱] → '태블릿 점검' → 켜기",
                new Check() { public Boolean ok() { return accessibilityOn(); } },
                "설정 열기", new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));

        addRow("알림 접근",
                "지금 재생 중인 유튜브 영상 제목을 확인하는 데 필요해요.\n목록에서 '태블릿 점검' → 허용",
                new Check() { public Boolean ok() { return notificationOn(); } },
                "설정 열기", new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));

        addRow("다른 앱 위에 표시",
                "잠금 화면을 띄우는 데 필요해요.",
                new Check() { public Boolean ok() { return Settings.canDrawOverlays(MainActivity.this); } },
                "설정 열기", new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri()));

        addRow("배터리 최적화 제외",
                "앱이 저절로 꺼지지 않게 해요. '허용'을 누르세요.",
                new Check() { public Boolean ok() { return batteryOk(); } },
                "설정 열기", new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri()));

        LinearLayout netCard = addRow("서버 연결 (Firebase)",
                "나중에 선생님 화면으로 보고를 보낼 연결이에요. 학교 와이파이에서 확인하세요.",
                new Check() { public Boolean ok() { return netOk; } },
                null, null);
        netCard.addView(button("다시 확인", new View.OnClickListener() {
            @Override public void onClick(View v) { runNetTest(); }
        }));

        TextView tip = text("💡 '제한된 설정' 안내가 뜨면서 접근성·알림 접근이 켜지지 않으면\n"
                + "아래 [앱 정보 열기] → 오른쪽 위 ⋮ → '제한된 설정 허용' → 다시 켜 보세요.", 14, 0xFF92400E, false);
        tip.setBackground(round(0xFFFEF3C7));
        tip.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.addView(tip, margin());
        root.addView(button("앱 정보 열기", open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri()))));

        // ───── 2단계: 기능 시험 ─────
        root.addView(section("2단계 · 기능 시험"));
        root.addView(text("① 유튜브에서 영상을 틀어 보고, 아래 '지금 재생 중'과 기록에 제목이 뜨는지 확인\n"
                + "② 크롬이나 삼성인터넷으로 youtube.com에 들어가 보고 기록에 주소가 뜨는지 확인\n"
                + "③ [유튜브 차단 시험] 켜고 유튜브 다시 열어 보기 → 홈으로 튕기면 성공\n"
                + "④ [잠금 화면 시험] 누르고 홈 버튼으로 다른 화면에 가 보기 → 잠금 화면이 덮이면 성공",
                14, 0xFF374151, false));

        blockBtn = button("", new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !Store.blockOn(MainActivity.this);
                Store.setBlock(MainActivity.this, on);
                Store.log(MainActivity.this, on ? "🧪 유튜브 차단 시험 켜짐" : "🧪 유튜브 차단 시험 꺼짐");
                refresh();
            }
        });
        root.addView(blockBtn);

        root.addView(button("🔒 잠금 화면 시험 (3초 뒤 10초 동안)", new View.OnClickListener() {
            @Override public void onClick(View v) { lockTest(); }
        }));

        root.addView(text("지금 재생 중", 15, 0xFF6B7280, true));
        nowView = text("", 16, 0xFF111827, false);
        root.addView(nowView);

        // ───── 기록 ─────
        root.addView(section("감지 기록 (최근 60개)"));
        root.addView(button("기록 지우기", new View.OnClickListener() {
            @Override public void onClick(View v) { Store.clear(MainActivity.this); refresh(); }
        }));
        logView = text("", 13, 0xFF1F2937, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setBackground(round(0xFFF3F4F6));
        logView.setPadding(dp(12), dp(10), dp(12), dp(10));
        root.addView(logView, margin());

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    @Override protected void onResume() {
        super.onResume();
        if (netOk == null) runNetTest();
        h.post(loop);
    }

    @Override protected void onPause() {
        h.removeCallbacks(loop);
        super.onPause();
    }

    // ───── 점검 ─────
    private boolean accessibilityOn() {
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(getPackageName() + "/") && WatchService.instance != null;
    }

    private boolean notificationOn() {
        String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(getPackageName() + "/");
    }

    private boolean batteryOk() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void runNetTest() {
        netOk = null;
        refresh();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = reach("https://tabletcheck-ping.firebaseio.com/.json")
                        || reach("https://tabletcheck-ping-default-rtdb.asia-southeast1.firebasedatabase.app/.json");
                netOk = ok;
                runOnUiThread(new Runnable() { @Override public void run() { refresh(); } });
            }
        }).start();
    }

    /** 서버까지 닿기만 하면(응답 코드가 무엇이든) 성공으로 본다. */
    private static boolean reach(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            return c.getResponseCode() > 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void lockTest() {
        Toast.makeText(this, "3초 뒤 잠금 화면이 떠요. 홈 버튼을 눌러 다른 화면으로 가 보세요.", Toast.LENGTH_LONG).show();
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (WatchService.instance != null) {
                    WatchService.instance.showLock(10);
                    Store.log(MainActivity.this, "🔒 잠금 화면 시험 (접근성 방식)");
                } else if (Settings.canDrawOverlays(MainActivity.this)) {
                    boolean ok = Overlay.show(getApplicationContext(),
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            "🔒", "선생님이 태블릿을 잠갔어요", "앞을 봐 주세요", 10);
                    Store.log(MainActivity.this, ok ? "🔒 잠금 화면 시험 (다른 앱 위에 표시 방식)" : "❌ 잠금 화면을 띄우지 못함");
                } else {
                    Store.log(MainActivity.this, "❌ 잠금 화면 시험 실패: 접근성 또는 '다른 앱 위에 표시'를 먼저 켜세요");
                }
            }
        }, 3000);
    }

    private void refresh() {
        int pass = 0;
        for (Row r : rows) {
            Boolean ok = r.check.ok();
            if (ok == null) { r.status.setText("⏳ 확인 중"); r.status.setTextColor(0xFF6B7280); }
            else if (ok) { r.status.setText("✅ 됨"); r.status.setTextColor(0xFF15803D); pass++; }
            else { r.status.setText("❌ 안 됨"); r.status.setTextColor(0xFFB91C1C); }
        }
        summary.setText("점검 결과: " + pass + " / " + rows.size() + " 통과" + (pass == rows.size() ? "  🎉" : ""));
        summary.setTextColor(pass == rows.size() ? 0xFF15803D : 0xFF111827);

        boolean on = Store.blockOn(this);
        blockBtn.setText(on ? "🚫 유튜브 차단 시험: 켜짐 (누르면 끄기)" : "유튜브 차단 시험: 꺼짐 (누르면 켜기)");

        String now = Store.now(this);
        nowView.setText(now.isEmpty() ? "(재생 중인 영상 없음)" : now);
        String log = Store.log(this);
        logView.setText(log.isEmpty() ? "(아직 기록 없음)" : log);
    }

    // ───── 화면 부품 ─────
    private LinearLayout addRow(String name, String desc, Check check, String btnText, Intent intent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(0xFFF3F4F6));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView n = text(name, 18, 0xFF111827, true);
        top.addView(n, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView st = text("", 17, 0xFF6B7280, true);
        top.addView(st);
        card.addView(top);
        card.addView(text(desc, 14, 0xFF4B5563, false));
        if (btnText != null && intent != null) card.addView(button(btnText, open(intent)));

        root.addView(card, margin());
        rows.add(new Row(st, check));
        return card;
    }

    private View.OnClickListener open(final Intent i) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { startActivity(i); }
                catch (Exception e) {
                    Toast.makeText(MainActivity.this, "설정 화면을 열 수 없어요. 학교 관리 정책으로 막혀 있을 수 있어요.", Toast.LENGTH_LONG).show();
                    Store.log(MainActivity.this, "❌ 설정 화면 열기 실패: " + i.getAction());
                }
            }
        };
    }

    private Uri pkgUri() { return Uri.parse("package:" + getPackageName()); }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setLineSpacing(0, 1.15f);
        v.setPadding(0, dp(4), 0, dp(4));
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    private TextView section(String s) {
        TextView v = text(s, 20, 0xFF2563EB, true);
        v.setPadding(0, dp(22), 0, dp(6));
        return v;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setOnClickListener(l);
        return b;
    }

    private GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(12));
        return g;
    }

    private LinearLayout.LayoutParams margin() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(10);
        return p;
    }
}
