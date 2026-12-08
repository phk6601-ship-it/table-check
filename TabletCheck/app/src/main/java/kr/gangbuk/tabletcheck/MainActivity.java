package kr.gangbuk.tabletcheck;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 학생 태블릿 첫 화면.
 * ① 반·번호·이름 등록 → ②~⑥ 권한 켜기 → 준비 끝.
 * 수업이 시작되면 GuardService가 이 화면을 불러 '화면 공유 허용'을 요청한다.
 */
public class MainActivity extends Activity {

    static final String EXTRA_ASK_CAPTURE = "askCapture";
    private static final int REQ_CAPTURE = 1001, REQ_NOTI = 1002, REQ_VPN = 1003;

    private interface Check { boolean ok(); }

    private static final class Step {
        final LinearLayout card; final TextView status; final Check check; final boolean optional;
        Step(LinearLayout c, TextView s, Check k, boolean o) { card = c; status = s; check = k; optional = o; }
    }

    private final List<Step> steps = new ArrayList<>();
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout root, regCard, stepsBox;
    private TextView whoView, sessView, doneView, logView;
    private Button handBtn, sendBtn, capBtn;
    private String pickedCls = "";
    private final List<Button> clsButtons = new ArrayList<>();
    private boolean busy;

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

        root.addView(text("수업 관리", 28, 0xFF111827, true));
        whoView = text("", 20, 0xFF2563EB, true);
        root.addView(whoView);
        sessView = text("", 16, 0xFF374151, false);
        root.addView(sessView);
        capBtn = button("📸 화면 공유 켜기", new View.OnClickListener() {
            @Override public void onClick(View v) { if (GuardService.activeNow()) requestCapture(); }
        });
        capBtn.setVisibility(View.GONE);
        root.addView(capBtn);
        handBtn = button("✋ 선생님께 질문하기", new View.OnClickListener() {
            @Override public void onClick(View v) {
                GuardService g = GuardService.instance;
                if (g != null && GuardService.activeNow()) {
                    g.raiseHand();
                    toast("선생님께 알렸어요. 잠시 기다려 주세요.");
                }
            }
        });
        handBtn.setVisibility(View.GONE);
        root.addView(handBtn);
        sendBtn = button("📤 선생님께 과제 보내기 (사진·화면)", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, SubmitActivity.class)); }
        });
        sendBtn.setVisibility(View.GONE);
        root.addView(sendBtn);

        if (!Cfg.configured()) {
            root.addView(text("⚠️ 서버 설정이 아직 안 된 버전이에요. 선생님께 알려 주세요.", 16, 0xFFB91C1C, true));
        }

        buildRegisterCard();
        stepsBox = new LinearLayout(this);
        stepsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(stepsBox);
        buildSteps();

        doneView = text("", 17, 0xFF15803D, true);
        doneView.setBackground(round(0xFFDCFCE7));
        doneView.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.addView(doneView, margin());

        // 선생님 메뉴(비밀번호)는 없앴어요: 등록을 바꿀 때는 선생님 사이트 ⚙️ 관리 → 등록된 태블릿 → 「등록 해제」
        TextView ver = text("수업 관리 앱 " + Store.version(this), 12, 0xFF9CA3AF, false);
        ver.setGravity(Gravity.CENTER);
        root.addView(ver, margin());
        logView = text("", 12, 0xFF374151, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setBackground(round(0xFFF3F4F6));
        logView.setPadding(dp(12), dp(10), dp(12), dp(10));
        logView.setVisibility(View.GONE);
        root.addView(logView, margin());

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent i) {
        if (i != null && i.getBooleanExtra(EXTRA_ASK_CAPTURE, false)) {
            i.removeExtra(EXTRA_ASK_CAPTURE);
            if (GuardService.activeNow() && !CaptureService.running) {
                h.postDelayed(new Runnable() { public void run() { requestCapture(); } }, 400);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        startGuardIfReady();
        h.post(loop);
    }

    @Override
    protected void onPause() {
        h.removeCallbacks(loop);
        super.onPause();
    }

    // ───────────────────────── ① 등록 ─────────────────────────
    private void buildRegisterCard() {
        regCard = card();
        regCard.addView(text("① 내 반과 번호 등록", 19, 0xFF111827, true));
        regCard.addView(text("선생님이 등록해 둔 명단과 맞아야 등록돼요.", 14, 0xFF4B5563, false));
        regCard.addView(text(Cfg.GRADE + "학년 몇 반이에요?", 15, 0xFF374151, true));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int c = 1; c <= Cfg.CLASS_COUNT; c++) {
            final String cs = String.valueOf(c);
            Button bt = button(c + "반", new View.OnClickListener() {
                @Override public void onClick(View v) { pickedCls = cs; paintClassButtons(); }
            });
            clsButtons.add(bt);
            row.addView(bt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        regCard.addView(row);

        final EditText num = new EditText(this);
        num.setHint("번호 (예: 7)");
        num.setInputType(InputType.TYPE_CLASS_NUMBER);
        num.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2)});
        num.setTextSize(20);
        final EditText name = new EditText(this);
        name.setHint("이름 (예: 김철수)");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10)});
        name.setTextSize(20);
        regCard.addView(num);
        regCard.addView(name);
        regCard.addView(button("등록하기", new View.OnClickListener() {
            @Override public void onClick(View v) { register(num.getText().toString().trim(), name.getText().toString().trim()); }
        }));
        root.addView(regCard, margin());
    }

    private void paintClassButtons() {
        for (int i = 0; i < clsButtons.size(); i++) {
            boolean on = String.valueOf(i + 1).equals(pickedCls);
            clsButtons.get(i).setBackgroundColor(on ? 0xFF2563EB : 0xFFE5E7EB);
            clsButtons.get(i).setTextColor(on ? 0xFFFFFFFF : 0xFF111827);
        }
    }

    private void register(final String numText, final String name) {
        if (busy) return;
        if (!Cfg.configured()) { toast("서버 설정이 안 된 버전이에요."); return; }
        if (pickedCls.isEmpty()) { toast("반을 골라 주세요."); return; }
        int n;
        try { n = Integer.parseInt(numText); } catch (Exception e) { n = 0; }
        if (n < 1 || n > Cfg.MAX_NUM) { toast("번호를 다시 확인해 주세요."); return; }
        if (name.isEmpty()) { toast("이름을 입력해 주세요."); return; }
        final String cls = pickedCls, num = String.valueOf(n);
        busy = true;
        toast("명단 확인 중…");
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                try {
                    String hash = Store.rosterHash(cls, num, name);
                    String remote = Fb.getString(MainActivity.this, "rosterHash/" + cls + "/" + num);
                    if (remote == null) {
                        err = "선생님이 아직 " + cls + "반 " + num + "번을 명단에 넣지 않았어요.";
                    } else if (!remote.equals(hash)) {
                        err = "번호나 이름이 명단과 달라요. 다시 확인해 주세요.";
                    } else {
                        String nm = Store.norm(name);
                        JSONObject d = new JSONObject()
                                .put("cls", cls).put("num", num).put("name", nm).put("hash", hash)
                                .put("model", Build.MODEL).put("at", Fb.serverTs());
                        Fb.db(MainActivity.this, "PUT", "devices/" + Store.uid(MainActivity.this), d.toString());
                        Store.setStudent(MainActivity.this, cls, num, nm, hash);
                        Store.clearUidChanged(MainActivity.this);
                        JSONObject st = new JSONObject()
                                .put("uid", Store.uid(MainActivity.this)).put("name", nm)
                                .put("state", "idle").put("ver", Store.version(MainActivity.this))
                                .put("model", Build.MODEL).put("seen", Fb.serverTs());
                        Fb.db(MainActivity.this, "PATCH", "classes/" + cls + "/status/" + num, st.toString());
                        Store.log(MainActivity.this, "👤 등록: " + Store.who(MainActivity.this));
                    }
                } catch (Exception e) {
                    err = "연결에 실패했어요. 와이파이를 확인해 주세요. (" + e.getMessage() + ")";
                }
                final String fe = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (fe != null) toast(fe);
                        else { toast("등록됐어요! 이제 아래 순서대로 켜 주세요."); startGuardIfReady(); refresh(); }
                    }
                });
            }
        }).start();
    }

    // ───────────────────────── ②~⑥ 권한 ─────────────────────────
    private void buildSteps() {
        addStep("② 사용 정보 접근", "수업 중 유튜브·AI 앱을 막는 데 필요해요.\n목록에서 '수업 관리' → 허용",
                new Check() { public boolean ok() { return Perm.usage(MainActivity.this); } },
                "설정 열기", open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)), false);
        addStep("③ 다른 앱 위에 표시", "선생님 잠금 화면을 띄우는 데 필요해요.",
                new Check() { public boolean ok() { return Perm.overlay(MainActivity.this); } },
                "설정 열기", open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri())), false);
        addStep("④ 알림 허용", "'수업 관리' 알림을 보여 줘요.",
                new Check() { public boolean ok() { return Perm.notif(MainActivity.this); } },
                "허용하기", new View.OnClickListener() { public void onClick(View v) { askNotif(); } }, false);
        addStep("⑤ 배터리 최적화 제외", "앱이 저절로 꺼지지 않게 해요. '허용'을 누르세요.",
                new Check() { public boolean ok() { return Perm.battery(MainActivity.this); } },
                "설정 열기", open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri())), false);
    }

    private void addStep(String title, String desc, Check check, String btn, View.OnClickListener onClick, boolean optional) {
        LinearLayout c = card();
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(text(title, 18, 0xFF111827, true), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView st = text("", 17, 0xFF6B7280, true);
        top.addView(st);
        c.addView(top);
        c.addView(text(desc, 14, 0xFF4B5563, false));
        c.addView(button(btn, onClick));
        stepsBox.addView(c, margin());
        steps.add(new Step(c, st, check, optional));
    }

    private void askNotif() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);
    }

    private void requestVpn() {
        Intent consent;
        try { consent = VpnService.prepare(this); }
        catch (Exception e) { toast("이 태블릿에서는 연결할 수 없어요. 건너뛰어도 돼요."); return; }
        if (consent != null) {
            try { startActivityForResult(consent, REQ_VPN); }
            catch (Exception e) { toast("이 태블릿에서는 연결할 수 없어요. 건너뛰어도 돼요."); }
        } else {
            startVpn();
        }
    }

    private void startVpn() {
        try { startService(new Intent(this, DnsVpnService.class)); } catch (Exception ignored) {}
    }

    private void startGuardIfReady() {
        if (!Store.registered(this) || !Perm.coreOk(this) || GuardService.running) return;
        try { startForegroundService(new Intent(this, GuardService.class)); }
        catch (Exception e) { Store.log(this, "❌ 관리 서비스 시작 실패: " + e.getMessage()); }
    }

    // ───────────────────────── 화면 공유 ─────────────────────────
    private void requestCapture() {
        if (CaptureService.running) return;
        new AlertDialog.Builder(this)
                .setTitle(GuardService.sessTeacher + " 선생님 수업이 시작됐어요")
                .setMessage("다음 창에서 '전체 화면'을 고르고 '시작'을 눌러 주세요.\n수업이 끝나면 자동으로 멈춰요.")
                .setCancelable(false)
                .setPositiveButton("확인", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                        try { startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE); }
                        catch (Exception e) { toast("화면 공유 창을 열 수 없어요."); }
                    }
                })
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) startVpn();
            else toast("연결하지 않았어요. 건너뛰어도 돼요.");
        } else if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                try {
                    startForegroundService(new Intent(this, CaptureService.class).putExtra("code", resultCode).putExtra("data", data));
                    moveTaskToBack(true);
                } catch (Exception e) {
                    Store.log(this, "❌ 화면 공유 시작 실패: " + e.getMessage());
                }
            } else {
                GuardService g = GuardService.instance;
                if (g != null) g.event("⚠️ 화면 공유를 허용하지 않음");
            }
        }
    }

    // ───────────────────────── 선생님 메뉴 ─────────────────────────
    private void askPin() {
        final EditText pin = new EditText(this);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setHint("선생님 비밀번호");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(pin, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("선생님 확인")
                .setView(box)
                .setPositiveButton("확인", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) { checkPin(pin.getText().toString().trim()); }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void checkPin(final String input) {
        new Thread(new Runnable() {
            @Override public void run() {
                String remote = null;
                boolean fetched = false;
                try { remote = Fb.getString(MainActivity.this, "config/pinHash"); fetched = true; } catch (Exception ignored) {}
                if (fetched && remote != null) Store.setPinHash(MainActivity.this, remote);
                // 인터넷을 끄고 기본 비밀번호로 여는 걸 막기: 서버에서 못 받으면 마지막으로 받아 둔 비밀번호로 확인
                if (remote == null) remote = Store.pinHash(MainActivity.this);
                final boolean noPin = remote == null && Cfg.DEFAULT_PIN.isEmpty();
                final boolean ok = remote != null
                        ? remote.equals(Store.sha256("pin|" + input))
                        : !Cfg.DEFAULT_PIN.isEmpty() && Cfg.DEFAULT_PIN.equals(input);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!ok && noPin) {
                            toast("선생님 비밀번호를 확인할 수 없어요. 인터넷에 연결한 뒤 다시 해 주세요.");
                            return;
                        }
                        if (!ok) {
                            toast("비밀번호가 틀렸어요.");
                            GuardService g = GuardService.instance;
                            if (g != null) g.event("⚠️ 선생님 메뉴 비밀번호 틀림");
                            return;
                        }
                        teacherMenu();
                    }
                });
            }
        }).start();
    }

    private void teacherMenu() {
        String[] items = {"반·번호 다시 등록", "최근 기록 보기/숨기기", "앱 정보 열기"};
        new AlertDialog.Builder(this)
                .setTitle("선생님 메뉴 · " + Store.version(this))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            Store.clearStudent(MainActivity.this);
                            stopService(new Intent(MainActivity.this, GuardService.class));
                            toast("다시 등록해 주세요.");
                            refresh();
                        } else if (which == 1) {
                            logView.setVisibility(logView.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                            refresh();
                        } else {
                            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri())); }
                            catch (Exception ignored) {}
                        }
                    }
                })
                .show();
    }

    // ───────────────────────── 화면 갱신 ─────────────────────────
    private void refresh() {
        boolean reg = Store.registered(this);
        whoView.setText("👤 " + Store.who(this));
        regCard.setVisibility(reg ? View.GONE : View.VISIBLE);
        stepsBox.setVisibility(reg ? View.VISIBLE : View.GONE);

        int pass = 0, required = 0;
        boolean nextMarked = false;
        for (Step s : steps) {
            if (!s.optional) required++;
            if (s.check.ok()) {
                if (!s.optional) pass++;
                s.status.setText("✅");
                s.status.setTextColor(0xFF15803D);
                s.card.setBackground(round(0xFFF0FDF4));
            } else if (s.optional) {
                s.status.setText("선택");
                s.status.setTextColor(0xFF9CA3AF);
                s.card.setBackground(round(0xFFF3F4F6));
            } else {
                s.status.setText(nextMarked ? "⬜" : "👉 지금");
                s.status.setTextColor(nextMarked ? 0xFF9CA3AF : 0xFFB45309);
                s.card.setBackground(round(nextMarked ? 0xFFF3F4F6 : 0xFFFEF3C7));
                nextMarked = true;
            }
        }
        boolean allOk = reg && pass == required;
        doneView.setVisibility(allOk ? View.VISIBLE : View.GONE);
        doneView.setText("✅ 준비 끝! 이제 이 앱을 닫아도 돼요.\n수업이 시작되면 '화면 공유' 창이 떠요 → '전체 화면' → 시작");

        if (!reg) sessView.setText("");
        else if (GuardService.activeNow()) sessView.setText("🟢 " + GuardService.sessTeacher + " 선생님 수업 중"
                + (CaptureService.running ? " · 화면 공유 중" : " · 화면 공유 꺼짐"));
        else sessView.setText(GuardService.running ? "⚪ 대기 중 (수업이 시작되면 자동으로 연결돼요)" : "⚠️ 관리 서비스가 꺼져 있어요");

        capBtn.setVisibility(reg && GuardService.activeNow() && !CaptureService.running ? View.VISIBLE : View.GONE);
        handBtn.setVisibility(reg && GuardService.activeNow() && !GuardService.handOff() ? View.VISIBLE : View.GONE);
        sendBtn.setVisibility(reg && GuardService.activeNow() && GuardService.submitOn() ? View.VISIBLE : View.GONE);
        handBtn.setText(GuardService.handSentRecently() ? "✋ 선생님께 알렸어요" : "✋ 선생님께 질문하기");

        if (logView.getVisibility() == View.VISIBLE) {
            String log = Store.log(this);
            logView.setText(log.isEmpty() ? "(기록 없음)" : log);
        }
    }

    // ───────────────────────── 화면 부품 ─────────────────────────
    private View.OnClickListener open(final Intent i) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { startActivity(i); }
                catch (Exception e) { toast("설정 화면을 열 수 없어요. 선생님께 알려 주세요."); }
            }
        };
    }

    private Uri pkgUri() { return Uri.parse("package:" + getPackageName()); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(0xFFF3F4F6));
        c.setPadding(dp(16), dp(12), dp(16), dp(12));
        return c;
    }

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
        TextView v = text(s, 18, 0xFF6B7280, true);
        v.setPadding(0, dp(26), 0, dp(4));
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
