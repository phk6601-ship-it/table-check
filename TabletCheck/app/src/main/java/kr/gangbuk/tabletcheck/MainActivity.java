package kr.gangbuk.tabletcheck;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 1001;
    private static final int REQ_NOTI = 1002;
    private static final int REQ_VPN = 1003;
    // 시험용 선생님 비밀번호 (본 앱에서는 선생님 화면에서 정하게 할 예정)
    private static final String TEACHER_PIN = "1234";

    private interface Check { Boolean ok(); }   // null = 확인 중

    private static final class Row {
        final TextView status; final Check check;
        Row(TextView s, Check c) { status = s; check = c; }
    }

    private final List<Row> rows = new ArrayList<>();
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private TextView summary, photoInfo, logView;
    private ImageView photo;
    private Button blockBtn, aiBtn;
    private TextView whoView;
    private volatile Boolean netOk = null;
    private long shownPhotoTs = -1;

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

        root.addView(text("태블릿 점검 (시험용 3탄)", 26, 0xFF111827, true));
        whoView = text("", 20, 0xFF2563EB, true);
        root.addView(whoView);
        root.addView(button("이름 바꾸기 (선생님 비밀번호 필요)", new View.OnClickListener() {
            @Override public void onClick(View v) { askPinThenEdit(); }
        }));
        root.addView(text("선생님이 수업 관리 기능을 시험해 보려고 설치한 앱이에요. "
                + "1단계 항목을 모두 ✅로 만든 뒤 선생님께 화면을 보여 주세요.\n"
                + "시험용이라 기록과 화면 사진은 이 태블릿 안에만 남고 밖으로 보내지 않아요.", 15, 0xFF4B5563, false));

        summary = text("", 20, 0xFF111827, true);
        summary.setPadding(0, dp(14), 0, dp(6));
        root.addView(summary);

        // ───── 1단계 ─────
        root.addView(section("1단계 · 권한 켜기"));

        addRow("사용 정보 접근",
                "지금 어떤 앱을 쓰는지 확인하고 유튜브를 차단하는 데 필요해요.\n목록에서 '태블릿 점검' → 허용",
                new Check() { public Boolean ok() { return usageOk(); } },
                "설정 열기", open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));

        addRow("다른 앱 위에 표시",
                "잠금 화면과 차단 화면을 띄우는 데 필요해요.",
                new Check() { public Boolean ok() { return Settings.canDrawOverlays(MainActivity.this); } },
                "설정 열기", open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri())));

        addRow("배터리 최적화 제외",
                "앱이 저절로 꺼지지 않게 해요. '허용'을 누르세요.",
                new Check() { public Boolean ok() { return batteryOk(); } },
                "설정 열기", open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri())));

        addRow("서버 연결 (Firebase)",
                "나중에 선생님 화면으로 보고를 보낼 연결이에요. 학교 와이파이에서 확인하세요.",
                new Check() { public Boolean ok() { return netOk; } },
                "다시 확인", new View.OnClickListener() { public void onClick(View v) { runNetTest(); } });

        addRow("관리 서비스 실행",
                "위 1·2번을 켜면 자동으로 시작돼요. 상단 알림에 '수업 관리 실행 중'이 보여요.",
                new Check() { public Boolean ok() { return GuardService.running; } },
                "시작", new View.OnClickListener() { public void onClick(View v) { startGuard(true); } });

        LinearLayout capCard = addRow("화면 사진 (10초마다)",
                "[시작] → 안내 창에서 '전체 화면' 고르기 → 시작. 아래 미리보기에 사진이 나오면 성공이에요.",
                new Check() { public Boolean ok() { return CaptureService.running && CaptureService.count > 0; } },
                "시작", new View.OnClickListener() { public void onClick(View v) { requestCapture(); } });
        capCard.addView(button("멈추기", new View.OnClickListener() {
            @Override public void onClick(View v) { stopService(new Intent(MainActivity.this, CaptureService.class)); }
        }));

        addRow("AI 사이트 차단 (VPN 연결)",
                "[연결] → '연결 요청' 창에서 확인. 태블릿 안에서만 도는 VPN이라 인터넷 속도에는 영향이 없어요.\n상단에 열쇠 🔑 모양이 보이면 연결된 거예요.",
                new Check() { public Boolean ok() { return DnsVpnService.running; } },
                "연결", new View.OnClickListener() { public void onClick(View v) { requestVpn(); } });

        TextView tip = text("💡 '설정 열기'를 눌러도 화면이 안 열리거나 스위치가 회색이면 "
                + "교육청 관리 정책으로 막힌 거예요. 그 항목 이름을 선생님께 알려 주세요.", 14, 0xFF92400E, false);
        tip.setBackground(round(0xFFFEF3C7));
        tip.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.addView(tip, margin());

        // ───── 2단계 ─────
        root.addView(section("2단계 · 기능 시험"));
        root.addView(text("① 유튜브 앱을 열어 보기 → 아래 기록에 '유튜브'가 뜨는지\n"
                + "② [유튜브 차단 시험] 켜고 유튜브 열기 → 1~2초 안에 홈으로 튕기면 성공\n"
                + "③ [잠금 화면 시험] 누르고 홈으로 가 보기 → 잠금 화면이 덮이면 성공\n"
                + "④ 화면 사진을 켠 채 (차단은 끄고) 유튜브 영상 틀기 → 10초 뒤 미리보기에 제목이 보이는지\n"
                + "⑤ [AI 차단 시험] 켜고 ChatGPT·Gemini 앱 열기 → 하던 화면으로 튕기면 성공\n"
                + "⑥ AI 차단을 켠 채 크롬에서 chatgpt.com 들어가기 → 차단 화면이 뜨고 사이트가 안 열리면 성공\n"
                + "   (이미 열려 있던 탭은 1~2분 정도 더 열릴 수 있어요)",
                14, 0xFF374151, false));

        blockBtn = button("", new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !Store.blockOn(MainActivity.this);
                Store.setBlock(MainActivity.this, on);
                Store.log(MainActivity.this, on ? "🧪 유튜브 차단 시험 켜짐" : "🧪 유튜브 차단 시험 꺼짐");
                if (on && !GuardService.running) startGuard(true);
                refresh();
            }
        });
        root.addView(blockBtn);

        aiBtn = button("", new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !Store.blockAi(MainActivity.this);
                Store.setBlockAi(MainActivity.this, on);
                Store.log(MainActivity.this, on ? "🧪 AI 차단 시험 켜짐" : "🧪 AI 차단 시험 꺼짐");
                if (on) {
                    if (!GuardService.running) startGuard(true);
                    if (!DnsVpnService.running) requestVpn();
                }
                refresh();
            }
        });
        root.addView(aiBtn);

        root.addView(button("🔒 잠금 화면 시험 (3초 뒤 10초 동안)", new View.OnClickListener() {
            @Override public void onClick(View v) { lockTest(); }
        }));

        root.addView(text("화면 사진 미리보기", 15, 0xFF6B7280, true));
        photoInfo = text("", 14, 0xFF111827, false);
        root.addView(photoInfo);
        photo = new ImageView(this);
        photo.setAdjustViewBounds(true);
        photo.setBackground(round(0xFF111827));
        photo.setPadding(dp(4), dp(4), dp(4), dp(4));
        root.addView(photo, margin());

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

        if (Store.studentName(this).isEmpty()) editStudent(true);
    }

    // ───── 학생 번호·이름 ─────
    private void editStudent(final boolean firstTime) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        final EditText num = new EditText(this);
        num.setHint("번호 (예: 3)");
        num.setInputType(InputType.TYPE_CLASS_NUMBER);
        num.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2)});
        num.setTextSize(20);
        final EditText name = new EditText(this);
        name.setHint("이름 (예: 김철수)");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        name.setTextSize(20);
        if (!firstTime) {
            num.setText(String.valueOf(Store.studentNum(this)));
            name.setText(Store.studentName(this));
        }
        box.addView(num);
        box.addView(name);

        final AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(firstTime ? "이 태블릿을 쓰는 학생을 알려 주세요" : "번호·이름 바꾸기")
                .setMessage("선생님 화면에 이 번호와 이름으로 표시돼요. 한 번 정하면 선생님만 바꿀 수 있어요.")
                .setView(box)
                .setCancelable(!firstTime)
                .setPositiveButton("저장", null)
                .setNegativeButton(firstTime ? null : "취소", null)
                .create();
        d.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override public void onShow(android.content.DialogInterface di) {
                d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        int n;
                        try { n = Integer.parseInt(num.getText().toString().trim()); } catch (Exception e) { n = 0; }
                        String nm = name.getText().toString().trim();
                        if (n < 1 || n > 30) { toast("번호는 1~30 사이로 입력하세요."); return; }
                        if (nm.isEmpty()) { toast("이름을 입력하세요."); return; }
                        Store.setStudent(MainActivity.this, n, nm);
                        Store.log(MainActivity.this, "👤 학생 등록: " + n + "번 " + nm);
                        d.dismiss();
                        refresh();
                    }
                });
            }
        });
        d.show();
    }

    private void askPinThenEdit() {
        final EditText pin = new EditText(this);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setHint("선생님 비밀번호");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(pin, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("선생님 확인")
                .setView(box)
                .setPositiveButton("확인", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface di, int w) {
                        if (TEACHER_PIN.equals(pin.getText().toString().trim())) editStudent(false);
                        else { toast("비밀번호가 틀렸어요."); Store.log(MainActivity.this, "⚠️ 이름 바꾸기 비밀번호 틀림"); }
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    @Override protected void onResume() {
        super.onResume();
        if (netOk == null) runNetTest();
        if (!GuardService.running && usageOk() && Settings.canDrawOverlays(this)) startGuard(false);
        h.post(loop);
    }

    @Override protected void onPause() {
        h.removeCallbacks(loop);
        super.onPause();
    }

    // ───── 점검 ─────
    @SuppressWarnings("deprecation")
    private boolean usageOk() {
        AppOpsManager ops = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        if (ops == null) return false;
        int mode = Build.VERSION.SDK_INT >= 29
                ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName())
                : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
        if (mode == AppOpsManager.MODE_DEFAULT) {
            return checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED;
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    private boolean batteryOk() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void runNetTest() {
        netOk = null;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = reach("https://tabletcheck-ping.firebaseio.com/.json")
                        || reach("https://tabletcheck-ping-default-rtdb.asia-southeast1.firebasedatabase.app/.json");
                netOk = ok;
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

    // ───── 동작 ─────
    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);
        }
    }

    private void startGuard(boolean fromButton) {
        if (!usageOk() || !Settings.canDrawOverlays(this)) {
            if (fromButton) toast("먼저 '사용 정보 접근'과 '다른 앱 위에 표시'를 켜 주세요.");
            return;
        }
        askNotificationPermission();
        try {
            startForegroundService(new Intent(this, GuardService.class));
        } catch (Exception e) {
            Store.log(this, "❌ 관리 서비스 시작 실패: " + e.getMessage());
        }
    }

    private void requestCapture() {
        if (CaptureService.running) { toast("이미 화면 사진 시험 중이에요."); return; }
        askNotificationPermission();
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } catch (Exception e) {
            Store.log(this, "❌ 화면 사진 허용 창을 열 수 없음: " + e.getMessage());
            toast("화면 사진 허용 창을 열 수 없어요. 교육청 정책으로 막혔을 수 있어요.");
        }
    }

    private void requestVpn() {
        if (DnsVpnService.running) { toast("이미 연결돼 있어요."); return; }
        Intent consent;
        try {
            consent = VpnService.prepare(this);
        } catch (Exception e) {
            Store.log(this, "❌ VPN 준비 실패: " + e.getMessage());
            toast("VPN을 쓸 수 없어요. 교육청 정책으로 막혔을 수 있어요.");
            return;
        }
        if (consent != null) {
            try { startActivityForResult(consent, REQ_VPN); }
            catch (Exception e) {
                Store.log(this, "❌ VPN 허용 창을 열 수 없음: " + e.getMessage());
                toast("VPN 허용 창을 열 수 없어요. 교육청 정책으로 막혔을 수 있어요.");
            }
        } else {
            startVpn();
        }
    }

    private void startVpn() {
        try { startService(new Intent(this, DnsVpnService.class)); }
        catch (Exception e) { Store.log(this, "❌ VPN 서비스 시작 실패: " + e.getMessage()); }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) startVpn();
            else Store.log(this, "⚠️ VPN 연결 허용이 취소됨");
            return;
        }
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Store.log(this, "⚠️ 화면 사진 허용이 취소됨");
            return;
        }
        Intent svc = new Intent(this, CaptureService.class)
                .putExtra("code", resultCode)
                .putExtra("data", data);
        try {
            startForegroundService(svc);
            toast("화면 사진 시험을 시작했어요. 10초마다 미리보기가 바뀌어요.");
        } catch (Exception e) {
            Store.log(this, "❌ 화면 사진 서비스 시작 실패: " + e.getMessage());
        }
    }

    private void lockTest() {
        if (!Settings.canDrawOverlays(this)) { toast("먼저 '다른 앱 위에 표시'를 켜 주세요."); return; }
        toast("3초 뒤 잠금 화면이 떠요. 홈 버튼을 눌러 다른 화면으로 가 보세요.");
        h.postDelayed(new Runnable() {
            @Override public void run() {
                boolean ok;
                if (GuardService.instance != null) {
                    GuardService.instance.showLock(10);
                    ok = true;
                } else {
                    ok = Overlay.show(getApplicationContext(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            "🔒", "선생님이 태블릿을 잠갔어요", "앞을 봐 주세요", 10);
                }
                Store.log(MainActivity.this, ok ? "🔒 잠금 화면 시험" : "❌ 잠금 화면을 띄우지 못함");
            }
        }, 3000);
    }

    // ───── 화면 갱신 ─────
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

        whoView.setText("👤 " + Store.who(this) + " 태블릿");
        boolean ai = Store.blockAi(this);
        aiBtn.setText(ai ? "🤖 AI 차단 시험: 켜짐 (누르면 끄기)" : "AI 차단 시험: 꺼짐 (누르면 켜기)");

        boolean on = Store.blockOn(this);
        blockBtn.setText(on ? "🚫 유튜브 차단 시험: 켜짐 (누르면 끄기)" : "유튜브 차단 시험: 꺼짐 (누르면 켜기)");

        long ts = CaptureService.lastTs;
        if (ts > 0) {
            String t = new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date(ts));
            photoInfo.setText("마지막 사진 " + t + " · " + (CaptureService.lastBytes / 1024) + "KB · "
                    + CaptureService.count + "장째" + (CaptureService.running ? "" : " (멈춤)"));
            if (ts != shownPhotoTs) {
                File f = CaptureService.photoFile(this);
                Bitmap bm = f.exists() ? BitmapFactory.decodeFile(f.getAbsolutePath()) : null;
                if (bm != null) { photo.setImageBitmap(bm); shownPhotoTs = ts; }
            }
        } else {
            photoInfo.setText(CaptureService.running ? "첫 사진을 만드는 중…" : "(아직 사진 없음)");
        }

        String log = Store.log(this);
        logView.setText(log.isEmpty() ? "(아직 기록 없음)" : log);
    }

    // ───── 화면 부품 ─────
    private LinearLayout addRow(String name, String desc, Check check, String btnText, View.OnClickListener onClick) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(0xFFF3F4F6));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(text(name, 18, 0xFF111827, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView st = text("", 17, 0xFF6B7280, true);
        top.addView(st);
        card.addView(top);
        card.addView(text(desc, 14, 0xFF4B5563, false));
        if (btnText != null) card.addView(button(btnText, onClick));

        root.addView(card, margin());
        rows.add(new Row(st, check));
        return card;
    }

    private View.OnClickListener open(final Intent i) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { startActivity(i); }
                catch (Exception e) {
                    toast("설정 화면을 열 수 없어요. 학교 관리 정책으로 막혀 있을 수 있어요.");
                    Store.log(MainActivity.this, "❌ 설정 화면 열기 실패: " + i.getAction());
                }
            }
        };
    }

    private Uri pkgUri() { return Uri.parse("package:" + getPackageName()); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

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
