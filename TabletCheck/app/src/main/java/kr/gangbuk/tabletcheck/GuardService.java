package kr.gangbuk.tabletcheck;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 수업 관리 서비스 (항상 실행).
 * - 대기 중: 30초마다 "우리 반 수업이 시작됐나?"만 확인. 화면 사진·사용 기록을 보내지 않는다.
 * - 수업 중: 2초마다 선생님 명령(잠금, 유튜브/AI 차단, 링크, 실시간 보기)을 확인하고 적용,
 *            15초마다 상태(지금 쓰는 앱, 권한)를 보고, 차단 등 사건은 바로 알린다.
 */
public class GuardService extends Service {

    static volatile boolean running;
    static GuardService instance;

    // ───── 수업 상태 (네트워크 스레드가 갱신, 메인 스레드가 적용) ─────
    static volatile boolean sessActive;
    /** 지금 화면 맨 앞이 브라우저인지 (CaptureService가 주소창 글자를 읽을지 결정) */
    static volatile boolean browserFg;
    static volatile String sessTeacher = "";
    private static volatile long sessEndsAt, sessStartedAt;
    private static volatile boolean sLock, sBlockYt, sBlockAi, sFocus;
    private static volatile String sLockMsg = "", sLiveNum = null;

    private static final Set<String> YT_APPS = new HashSet<>(Arrays.asList(
            "com.google.android.youtube", "com.google.android.apps.youtube.kids"));

    static final Set<String> AI_APPS = new HashSet<>(Arrays.asList(
            "com.openai.chatgpt", "com.google.android.apps.bard", "ai.x.grok", "com.anthropic.claude",
            "ai.perplexity.app.android", "com.microsoft.copilot", "com.deepseek.chat", "com.wrtn.app",
            "com.mathpresso.qanda", "com.education.android.h.intelligence"));

    private static final String[] AI_KEYWORDS = {
            "chatgpt", "gemini", "grok", "claude", "perplexity", "copilot",
            "deepseek", "뤼튼", "wrtn", "콴다", "qanda", "gauth"};

    private static final Set<String> IGNORE = new HashSet<>(Arrays.asList(
            "com.android.systemui", "com.samsung.android.honeyboard",
            "com.google.android.inputmethod.latin", "com.sec.android.inputmethod", "android",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller"));

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService net;
    private UsageStatsManager usm;
    private final Map<String, Boolean> aiCache = new HashMap<>();
    private final Set<String> browsers = new HashSet<>(Arrays.asList(
            "com.android.chrome", "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta",
            "com.naver.whale", "com.microsoft.emmx", "org.mozilla.firefox", "com.brave.browser",
            "com.opera.browser", "com.duckduckgo.mobile.android"));
    private final Map<String, Long> evRate = new HashMap<>();
    private final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();

    // 메인 스레드 전용
    private long lastQuery;
    private String fg = "";
    private String lastNormal, homePkg, linkPkg;
    private boolean ytAllowed;
    private long lastBlock, lastFocus;

    // 네트워크 스레드 전용
    private long lastPoll, lastStatus, lastSeen, lastLinkTs, lastCapReq, lastVpnCheck, lastMsgTs;
    private volatile boolean statusDirty = true;
    private volatile String curApp = "", curPkg = "";

    // ───────────────────────── 생명주기 ─────────────────────────
    @Override
    public void onCreate() {
        super.onCreate();
        try {
            Notification n = notif("대기 중");
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(1, n);
        } catch (Exception e) {
            Store.log(this, "❌ 관리 서비스 시작 실패: " + e.getMessage());
            stopSelf();
            return;
        }
        usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        try {
            ResolveInfo ri = getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) homePkg = ri.activityInfo.packageName;
        } catch (Exception ignored) {}
        try {
            for (ResolveInfo ri : getPackageManager().queryIntentActivities(
                    new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), PackageManager.MATCH_ALL)) {
                if (ri.activityInfo != null) browsers.add(ri.activityInfo.packageName);
            }
        } catch (Exception ignored) {}
        lastQuery = System.currentTimeMillis() - 10_000;
        running = true;
        instance = this;
        Store.log(this, "✅ 관리 서비스 시작");
        main.post(tick);
        net = Executors.newSingleThreadScheduledExecutor();
        net.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() { try { netTick(); } catch (Throwable ignored) {} }
        }, 500, 1000, TimeUnit.MILLISECONDS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override
    public void onDestroy() {
        main.removeCallbacks(tick);
        if (net != null) net.shutdownNow();
        Overlay.MAIN.hide();
        Overlay.CHIP.hide();
        if (running) Store.log(this, "⛔ 관리 서비스 멈춤");
        running = false;
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private Notification notif(String state) {
        return Notif.make(this, "guard", "수업 관리", "수업 관리 · " + state, Store.who(this),
                android.R.drawable.ic_lock_lock);
    }

    private void updateNotif(final String state) {
        main.post(new Runnable() {
            @Override public void run() {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(1, notif(state));
            }
        });
    }

    static boolean activeNow() { return sessActive && System.currentTimeMillis() < sessEndsAt; }

    // ───────────────────────── 메인 스레드: 1초마다 적용 ─────────────────────────
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try { enforce(); } catch (Exception ignored) {}
            main.postDelayed(this, 1000);
        }
    };

    private void enforce() {
        detectForeground();
        boolean act = activeNow();
        DnsVpnService.blockAiNow = act && sBlockAi;

        // 잠금
        if (act && sLock) {
            String msg = sLockMsg == null || sLockMsg.isEmpty() ? "앞을 봐 주세요" : sLockMsg;
            Overlay.MAIN.show(this, "lock:" + msg, "🔒", sessTeacher + " 선생님이 태블릿을 잠갔어요", msg, 0);
        } else if (Overlay.MAIN.key().startsWith("lock:")) {
            Overlay.MAIN.hide();
        }

        // 실시간 보기 표시
        boolean live = act && sLiveNum != null && sLiveNum.equals(Store.num(this));
        CaptureService.live = live;
        if (live) Overlay.CHIP.chip(this, "👀 선생님이 화면을 보고 있어요");
        else Overlay.CHIP.hide();

        if (!act || sLock) return;

        if (YT_APPS.contains(fg) && sBlockYt && !ytAllowed) {
            block("유튜브 앱", "🚫", "수업 중에는 유튜브를 볼 수 없어요");
        } else if (isAiApp(fg) && sBlockAi) {
            block("AI 앱(" + Store.label(this, fg) + ")", "🤖", "AI 앱은 선생님이 허용할 때만 쓸 수 있어요");
        } else if (sFocus && linkPkg != null && !fg.isEmpty() && !fg.equals(linkPkg)
                && !fg.equals(getPackageName()) && !IGNORE.contains(fg)) {
            focusBack();
        }
    }

    @SuppressWarnings("deprecation")
    private void detectForeground() {
        if (usm == null) return;
        long now = System.currentTimeMillis();
        UsageEvents ev = usm.queryEvents(lastQuery, now);
        lastQuery = now;
        UsageEvents.Event e = new UsageEvents.Event();
        String top = null;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) top = e.getPackageName();
        }
        if (top == null || IGNORE.contains(top) || top.equals(fg)) return;
        fg = top;
        browserFg = browsers.contains(top);
        String label = top.equals(homePkg) ? "홈 화면" : Store.label(this, top);
        curPkg = top;
        curApp = label;
        statusDirty = true;
        if (top.equals(getPackageName())) return;
        Store.log(this, "📱 " + label);
        if (YT_APPS.contains(top)) {
            if (activeNow() && !(sBlockYt && !ytAllowed)) event("▶ 유튜브 앱 사용");
        } else if (isAiApp(top)) {
            // 차단 중이면 block()에서 알림
            if (activeNow() && !sBlockAi) event("🤖 AI 앱 사용: " + label);
        } else if (!top.equals(homePkg) && !browsers.contains(top)) {
            lastNormal = top;
        }
    }

    static boolean aiBlockOn() { return activeNow() && sBlockAi; }

    /** CaptureService가 주소창에서 AI 사이트 주소를 읽었을 때 (메인 스레드에서 호출) */
    void onAiSite(String domain) {
        if (!activeNow() || !browserFg) return;
        if (!sBlockAi) { event("🌐 AI 사이트 사용: " + domain); return; }
        if (sLock) return;
        long now = System.currentTimeMillis();
        if (now - lastBlock < 2000) return;
        lastBlock = now;
        // 브라우저 자체가 AI 사이트를 띄우고 있으므로 브라우저로 되돌리지 않고 홈 화면으로 보낸다
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {}
        event("🤖 AI 사이트 차단: " + domain);
        Overlay.MAIN.show(this, "block", "🤖", "AI 사이트는 선생님이 허용할 때만 쓸 수 있어요",
                domain + " · 브라우저를 닫고 수업 화면으로 돌아가세요", 4);
    }

    boolean isAiApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (AI_APPS.contains(pkg)) return true;
        Boolean c = aiCache.get(pkg);
        if (c != null) return c;
        String label = Store.label(this, pkg).toLowerCase(Locale.ROOT);
        boolean ai = false;
        for (String k : AI_KEYWORDS) if (label.contains(k)) { ai = true; break; }
        aiCache.put(pkg, ai);
        return ai;
    }

    private void block(String what, String icon, String title) {
        long now = System.currentTimeMillis();
        if (now - lastBlock < 2000) return;
        lastBlock = now;
        String backTo = null;
        Intent back = null;
        String target = linkPkg != null ? linkPkg : lastNormal;   // 선생님이 보낸 링크 화면이 있으면 그쪽으로
        if (target != null) {
            back = getPackageManager().getLaunchIntentForPackage(target);
            if (back != null) backTo = target;
        }
        if (back == null) back = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(back);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                backTo = null;
            } catch (Exception ignored) {}
        }
        String where = backTo != null ? Store.label(this, backTo) : "홈 화면";
        event("🚫 " + what + " 차단");
        Overlay.MAIN.show(this, "block", icon, title,
                backTo != null ? "하던 화면(" + where + ")으로 돌아갈게요" : "선생님 설정으로 차단되었어요", 3);
    }

    private void focusBack() {
        long now = System.currentTimeMillis();
        if (now - lastFocus < 3000) return;
        lastFocus = now;
        Intent i = getPackageManager().getLaunchIntentForPackage(linkPkg);
        if (i == null) return;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); } catch (Exception ignored) { return; }
        event("🎯 집중 모드: " + curApp + " → 수업 화면으로");
    }

    private void openLink(String url) {
        try {
            Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ResolveInfo ri = getPackageManager().resolveActivity(v, PackageManager.MATCH_DEFAULT_ONLY);
            String pkg = ri != null && ri.activityInfo != null ? ri.activityInfo.packageName : null;
            linkPkg = (pkg == null || "android".equals(pkg)) ? null : pkg;
            String u = url.toLowerCase(Locale.ROOT);
            ytAllowed = u.contains("youtube.com") || u.contains("youtu.be");
            startActivity(v);
            event("🔗 링크 열림");
        } catch (Exception e) {
            event("❌ 링크를 열지 못함");
        }
    }

    /** 선생님이 보낸 메시지(경고·칭찬 등)를 6초 동안 화면 가득 보여 준다. */
    private void showMsg(String icon, String text) {
        if (sLock) return;   // 잠금 중이면 잠금 화면이 우선
        Store.log(this, "💬 선생님 메시지: " + text);
        Overlay.MAIN.show(this, "msg:" + System.nanoTime(), icon, text,
                (sessTeacher.isEmpty() ? "" : sessTeacher + " ") + "선생님이 보낸 메시지", 6);
    }

    private void askCapture() {
        if (CaptureService.running) return;
        try {
            startActivity(new Intent(this, MainActivity.class)
                    .putExtra(MainActivity.EXTRA_ASK_CAPTURE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (Exception ignored) {}
    }

    /** 선생님 화면에 보낼 사건. 같은 내용은 10초에 한 번만. */
    void event(String msg) {
        long now = System.currentTimeMillis();
        synchronized (evRate) {
            Long last = evRate.get(msg);
            if (last != null && now - last < 10_000) return;
            evRate.put(msg, now);
        }
        Store.log(this, msg);
        if (activeNow()) events.add(msg);
    }

    // ───────────────────────── 네트워크 스레드 ─────────────────────────
    private void netTick() {
        if (!Cfg.configured() || !Store.registered(this)) return;
        long now = System.currentTimeMillis();

        if (Store.uidChanged(this)) reRegister();

        if (sessActive && now >= sessEndsAt) onSessionEnd();

        long every = sessActive ? Cfg.ACTIVE_POLL_MS : Cfg.IDLE_POLL_MS;
        if (now - lastPoll >= every) {
            lastPoll = now;
            pollSession();
        }

        if (sessActive) {
            if ((statusDirty && now - lastStatus >= 2000) || now - lastStatus >= Cfg.STATUS_MS) pushStatus();
            flushEvents();
        } else if (now - lastSeen >= Cfg.IDLE_SEEN_MS) {
            pushSeen();
        }

        if (now - lastVpnCheck >= 60_000) { lastVpnCheck = now; main.post(ensureVpn); }
    }

    private final Runnable ensureVpn = new Runnable() {
        @Override public void run() {
            if (!DnsVpnService.running && Perm.vpnConsented(GuardService.this)) {
                try { startService(new Intent(GuardService.this, DnsVpnService.class)); } catch (Exception ignored) {}
            }
        }
    };

    private void pollSession() {
        JSONObject s;
        try {
            s = Fb.getObj(this, "classes/" + Store.cls(this) + "/session");
        } catch (Exception e) {
            return;   // 연결 실패: 마지막으로 받은 상태를 수업 끝 시각까지 유지
        }
        long now = System.currentTimeMillis();
        boolean act = s != null && s.optBoolean("active") && now < s.optLong("endsAt");
        long started = s == null ? 0 : s.optLong("startedAt");

        if (act && (!sessActive || started != sessStartedAt)) onSessionStart(s, started);
        else if (!act && sessActive) { onSessionEnd(); return; }
        if (!act) return;

        sessTeacher = s.optString("teacherName", "");
        sessEndsAt = s.optLong("endsAt");
        boolean newLock = s.optBoolean("lock");
        if (newLock != sLock) statusDirty = true;
        sLock = newLock;
        sLockMsg = s.optString("lockMsg", "");
        sBlockYt = s.optBoolean("blockYt");
        sBlockAi = s.optBoolean("blockAi");
        sFocus = s.optBoolean("focus");
        sLiveNum = s.isNull("liveNum") ? null : s.optString("liveNum", null);

        JSONObject link = s.optJSONObject("link");
        if (link != null) {
            long ts = link.optLong("ts");
            if (ts > lastLinkTs) {
                lastLinkTs = ts;
                String to = link.optString("to", "all");
                if ("all".equals(to) || Arrays.asList(to.split(",")).contains(Store.num(this))) {
                    final String url = link.optString("url", "");
                    if (url.startsWith("http")) main.post(new Runnable() { public void run() { openLink(url); } });
                }
            }
        }
        JSONObject msg = s.optJSONObject("msg");
        if (msg != null) {
            long ts = msg.optLong("ts");
            if (ts > lastMsgTs) {
                lastMsgTs = ts;
                String to = msg.optString("to", "all");
                boolean recent = System.currentTimeMillis() - ts < 60_000;   // 늦게 연결된 태블릿에 지난 메시지가 뜨지 않게
                if (recent && ("all".equals(to) || Arrays.asList(to.split(",")).contains(Store.num(this)))) {
                    final String text = msg.optString("text", "");
                    final String icon = msg.optString("icon", "⚠️");
                    if (!text.isEmpty()) main.post(new Runnable() { public void run() { showMsg(icon, text); } });
                }
            }
        }
        long capReq = s.optLong("captureReq");
        if (capReq > lastCapReq) {
            lastCapReq = capReq;
            main.post(new Runnable() { public void run() { askCapture(); } });
        }
    }

    private void onSessionStart(JSONObject s, long started) {
        sessStartedAt = started;
        sessEndsAt = s.optLong("endsAt");
        sessTeacher = s.optString("teacherName", "");
        sessActive = true;
        lastLinkTs = 0;
        lastMsgTs = 0;
        lastCapReq = s.optLong("captureReq");
        statusDirty = true;
        main.post(new Runnable() {
            @Override public void run() {
                ytAllowed = false;
                linkPkg = null;
                askCapture();
            }
        });
        updateNotif(sessTeacher + " 선생님 수업 중");
        event("✅ 수업 연결됨");
    }

    private void onSessionEnd() {
        sessActive = false;
        sLock = false;
        sLiveNum = null;
        sFocus = false;
        main.post(new Runnable() {
            @Override public void run() {
                DnsVpnService.blockAiNow = false;
                CaptureService.live = false;
                Overlay.MAIN.hide();
                Overlay.CHIP.hide();
                linkPkg = null;
                ytAllowed = false;
                stopService(new Intent(GuardService.this, CaptureService.class));
            }
        });
        events.clear();
        updateNotif("대기 중");
        Store.log(this, "⏹ 수업 끝");
        pushSeen();
    }

    private String statusPath() { return "classes/" + Store.cls(this) + "/status/" + Store.num(this); }

    private void pushStatus() {
        try {
            JSONObject perm = new JSONObject()
                    .put("usage", Perm.usage(this))
                    .put("overlay", Perm.overlay(this))
                    .put("battery", Perm.battery(this))
                    .put("vpn", DnsVpnService.running)
                    .put("capture", CaptureService.running);
            JSONObject st = new JSONObject()
                    .put("uid", Store.uid(this))
                    .put("name", Store.name(this))
                    .put("state", "active")
                    .put("app", curApp)
                    .put("pkg", curPkg)
                    .put("locked", sLock)
                    .put("perm", perm)
                    .put("ver", Store.version(this))
                    .put("model", Build.MODEL)
                    .put("ts", Fb.serverTs())
                    .put("seen", Fb.serverTs());
            Fb.db(this, "PUT", statusPath(), st.toString());
            statusDirty = false;
            lastStatus = System.currentTimeMillis();
        } catch (Exception ignored) {
            lastStatus = System.currentTimeMillis() - Cfg.STATUS_MS + 5000;   // 5초 뒤 다시 시도
        }
    }

    private void pushSeen() {
        try {
            JSONObject st = new JSONObject()
                    .put("uid", Store.uid(this))
                    .put("name", Store.name(this))
                    .put("state", "idle")
                    .put("ver", Store.version(this))
                    .put("model", Build.MODEL)
                    .put("seen", Fb.serverTs());
            Fb.db(this, "PATCH", statusPath(), st.toString());
            lastSeen = System.currentTimeMillis();
        } catch (Exception ignored) {
            lastSeen = System.currentTimeMillis() - Cfg.IDLE_SEEN_MS + 60_000;
        }
    }

    private void flushEvents() {
        String msg;
        while ((msg = events.peek()) != null) {
            try {
                JSONObject ev = new JSONObject()
                        .put("num", Store.num(this))
                        .put("name", Store.name(this))
                        .put("msg", msg)
                        .put("ts", Fb.serverTs());
                Fb.db(this, "POST", "classes/" + Store.cls(this) + "/events", ev.toString());
                events.poll();
            } catch (Exception e) {
                return;
            }
        }
    }

    /** 로그인 계정이 바뀌었을 때 같은 반·번호로 다시 등록 (명단 확인값은 저장해 둔 것 사용). */
    private void reRegister() {
        try {
            JSONObject d = new JSONObject()
                    .put("cls", Store.cls(this)).put("num", Store.num(this))
                    .put("name", Store.name(this)).put("hash", Store.hash(this))
                    .put("model", Build.MODEL).put("at", Fb.serverTs());
            Fb.db(this, "PUT", "devices/" + Store.uid(this), d.toString());
            Store.clearUidChanged(this);
        } catch (Exception ignored) {}
    }
}
