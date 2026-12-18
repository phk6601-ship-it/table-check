package kr.gangbuk.tabletcheck;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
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
    private static volatile boolean sLock, sBlockYt, sBlockAi, sFocus, sBlockGame, sAllowOnly, sNoHand, sHandOn, sSubmitOn;
    private static volatile Set<String> sAllowSet = new HashSet<>();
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

    // 대표 게임 앱 (앱 정보의 '게임' 분류로도 함께 판단)
    private static final Set<String> GAME_APPS = new HashSet<>(Arrays.asList(
            "com.roblox.client", "com.supercell.brawlstars", "com.supercell.clashroyale",
            "com.supercell.clashofclans", "com.mojang.minecraftpe", "com.pubg.krmobile", "com.tencent.ig",
            "com.innersloth.spacemafia", "com.kiloo.subwaysurf", "com.nexon.kart", "com.devsisters.ck",
            "com.devsisters.gb", "com.nianticlabs.pokemongo", "com.nexon.maplem.global", "com.nexon.bluearchive",
            "com.sandboxol.blockymods", "com.miHoYo.GenshinImpact", "com.dts.freefireth", "com.fingersoft.hillclimb",
            "com.outfit7.mytalkingtomfriends", "com.king.candycrushsaga", "io.voodoo.paper2",
            "com.ea.gp.fifamobile", "com.nexon.fo4m", "com.netmarble.mherosgb"));

    private static final String[] GAME_KEYWORDS = {
            "로블록스", "roblox", "브롤스타즈", "brawl stars", "클래시", "clash", "마인크래프트", "minecraft",
            "배틀그라운드", "pubg", "포트나이트", "fortnite", "쿠키런", "카트라이더", "메이플스토리", "어몽어스", "among us",
            "서브웨이 서퍼", "subway surfers", "프리 파이어", "free fire", "원신", "genshin"};

    private static final Set<String> IGNORE = new HashSet<>(Arrays.asList(
            "com.android.systemui", "com.samsung.android.honeyboard",
            "com.google.android.inputmethod.latin", "com.sec.android.inputmethod", "android",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller"));

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService net;
    private UsageStatsManager usm;
    private final Map<String, Boolean> aiCache = new HashMap<>();
    private final Map<String, Boolean> gameCache = new HashMap<>();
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
    private long lastBlock, lastFocus, lastHand;
    private volatile long handSentUntil;

    // 네트워크 스레드 전용
    private long lastPoll, lastStatus, lastSeen, lastLinkTs, lastCapReq, lastVpnCheck, lastMsgTs, lastFileTs;
    private volatile boolean statusDirty = true;
    private volatile boolean handPending, appsPending;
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
        // 앱이 켜지기 전에 이미 열려 있던 앱(예: 미리 켜 둔 유튜브 숏츠)도 알아채도록 6시간 전 기록부터 읽어요
        // 수업 전에 열어 둔 앱도 잡도록 6시간 전부터 읽되, 태블릿을 다시 켠 시각보다 앞의 기록은 쓰지 않는다
        long nowMs = System.currentTimeMillis();
        lastQuery = Math.max(nowMs - 6L * 3600_000L, nowMs - android.os.SystemClock.elapsedRealtime());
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
        Overlay.WARN.hide();
        Overlay.DIM.hide();
        setMuted(false);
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

    /** 지금 수업의 고유 번호(시작 시각). 과제 제출 위치에 쓰인다. */
    static long sessionId() { return sessStartedAt; }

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

        // 삼성 DeX(데스크톱 모드): 창이 여러 개 떠서 차단을 피할 수 있으니 수업 중에는 막는다
        boolean dex = dexOn();
        if (dex != dexNow) {
            dexNow = dex;
            statusDirty = true;
            if (act) event(dex ? "🖥️ DeX(데스크톱 모드) 켬" : "🖥️ DeX 끔");
        }
        boolean restrict = sBlockYt || sBlockAi || sBlockGame || sAllowOnly || sFocus;
        if (act && dex && restrict && !sLock) {
            Overlay.MAIN.show(this, "dex", "🖥️", "DeX(데스크톱 모드)를 꺼 주세요",
                    "수업 중에는 DeX를 쓸 수 없어요.\n화면 위에서 아래로 내려 「DeX」를 누르면 바로 풀려요.", 0);
        } else if ("dex".equals(Overlay.MAIN.key())) {
            Overlay.MAIN.hide();
        }

        // 실시간 보기 표시
        boolean live = act && sLiveNum != null && sLiveNum.equals(Store.num(this));
        CaptureService.live = live;
        if (live) Overlay.CHIP.chip(this, "👀 선생님이 화면을 보고 있어요");
        else Overlay.CHIP.hide();

        // ✋ 질문 버튼 (수업 중, 잠금이 아닐 때)
        if (act && !sLock) {
            boolean sent = System.currentTimeMillis() < handSentUntil;
            // 선생님이 「질문 받기」·「제출 받기」를 켰을 때만 버튼을 띄운다
            if (sHandOn) Overlay.HAND.button(this, sent ? "✋ 보냈어요" : "✋ 질문", sent ? 0xE615803D : 0xD92563EB, handTap);
            else Overlay.HAND.hide();
            if (sSubmitOn) {
                int y = sHandOn ? Math.round(78 * getResources().getDisplayMetrics().density) : 0;
                Overlay.SEND.button(this, "📤 제출", 0xD90F766E, y, sendTap);
            } else Overlay.SEND.hide();
        } else {
            Overlay.HAND.hide();
            Overlay.SEND.hide();
        }

        if (!act || sLock) {
            checkYtFloating(false);
            return;
        }
        checkYtFloating(sBlockYt && !ytAllowed);

        if (sAllowOnly && !allowedNow(fg)) {
            block("허용하지 않은 앱(" + Store.label(this, fg) + ")", "✅", "지금은 선생님이 허용한 앱만 쓸 수 있어요");
        } else if (YT_APPS.contains(fg) && sBlockYt && !ytAllowed) {
            block("유튜브 앱", "🚫", "수업 중에는 유튜브를 볼 수 없어요", true);
        } else if (isAiApp(fg) && sBlockAi) {
            block("AI 앱(" + Store.label(this, fg) + ")", "🤖", "AI 앱은 선생님이 허용할 때만 쓸 수 있어요");
        } else if (sBlockGame && isGame(fg)) {
            block("게임(" + Store.label(this, fg) + ")", "🎮", "수업 중에는 게임을 할 수 없어요");
        } else if (sFocus && linkPkg != null && !fg.isEmpty() && !fg.equals(linkPkg)
                && !fg.equals(getPackageName()) && !IGNORE.contains(fg)) {
            focusBack();
        } else {
            checkSplitScreen();
        }
    }

    /** 화면 분할·팝업 창: 지금 손대고 있는 앱 말고도 화면에 떠 있는 앱 (안드로이드는 같이 '실행 중'으로 둔다) */
    private final java.util.HashMap<String, Long> resumedAt = new java.util.HashMap<>();
    private final java.util.HashMap<String, Long> pausedAt = new java.util.HashMap<>();
    private final java.util.HashMap<String, Long> stoppedAt = new java.util.HashMap<>();
    private long fgTs = 0;

    // 기록은 화면(액티비티)마다 따로 둔다: 키 = "앱/화면". 한 앱 안에서 화면이 바뀌어도 헷갈리지 않게
    private static long ts(java.util.HashMap<String, Long> m, String key) {
        Long v = m.get(key);
        return v == null ? 0 : v;
    }

    private java.util.List<String> keysOf(String pk) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String pre = pk + "/";
        for (String k : resumedAt.keySet()) if (k.startsWith(pre)) out.add(k);
        return out;
    }

    /** 화면 분할·팝업 창처럼 지금도 움직이고 있는 앱 */
    private boolean onScreen(String pk) {
        for (String k : keysOf(pk)) {
            long r = ts(resumedAt, k);
            if (r > ts(pausedAt, k) && r > ts(stoppedAt, k)) return true;
        }
        return false;
    }

    /** 작은 창(PIP): 멈춤(pause)만 되고 닫힘(stop)은 안 된 채 1초 넘게 화면에 남아 있는 앱 */
    private boolean pipLike(String pk) {
        if (Build.VERSION.SDK_INT < 29) return false;   // 옛 안드로이드는 '닫힘' 기록이 없다
        long now = System.currentTimeMillis();
        for (String k : keysOf(pk)) {
            long p = ts(pausedAt, k);
            if (p > 0 && p >= ts(resumedAt, k) && p > ts(stoppedAt, k) && now - p > 1200) return true;
        }
        return false;
    }

    /** 아직 닫히지 않은 화면이 하나라도 있는 앱 */
    private boolean alive(String pk) {
        for (String k : keysOf(pk)) if (ts(resumedAt, k) > ts(stoppedAt, k)) return true;
        return false;
    }

    private long ytFloatSince = 0, lastYtHome = 0;

    /** 유튜브가 작은 창(PIP)이나 팝업·화면 분할로 떠 있으면: 영상을 멈추고, 닫으라고 알린다 */
    private void checkYtFloating(boolean blockNow) {
        String yt = null;
        if (blockNow) {
            for (String pk : YT_APPS) {
                // 지금 손대고 있는 앱이 유튜브여도(팝업 창을 눌렀을 때) 덮개를 유지한다
                if (!alive(pk)) continue;   // 닫힌 창
                if (pk.equals(fg) && ytFloatSince == 0) continue;     // 처음 연 전체 화면 유튜브는 block()이 맡는다
                if (pk.equals(fg) || onScreen(pk) || pipLike(pk)) { yt = pk; break; }
            }
        }
        if (yt == null) {
            if (ytFloatSince != 0) {
                ytFloatSince = 0;
                Overlay.DIM.hide();
                setMuted(false);
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (ytFloatSince == 0) {
            ytFloatSince = now;
            event("🚫 유튜브 앱 (팝업·작은 창·화면 분할) 차단");
            pauseMedia();
            // 화면 분할은 홈으로 보내면 닫힌다 (영상을 먼저 멈췄으니 작은 창으로 바뀌지 않는다)
            if (onScreen(yt)) {
                main.postDelayed(new Runnable() {
                    @Override public void run() {
                        try {
                            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        } catch (Exception ignored) {}
                    }
                }, 400);
            }
        } else if (now - lastYtHome > 1000) {
            lastYtHome = now;
            pauseMedia();
        }
        // 쇼츠·광고는 일시정지를 무시하고, 팝업 창은 홈으로 보내도 안 닫힌다 → 소리를 끄고 화면을 덮는다
        setMuted(true);
        Overlay.DIM.dim(this, "yt", "🚫 유튜브 창을 닫아 주세요",
                "수업 중에는 유튜브를 볼 수 없어요.\n유튜브 창 맨 위 가운데 막대를 누른 뒤 ✕를 누르면 닫혀요.\n닫으면 화면이 다시 밝아지고 소리도 돌아와요.");
    }

    private boolean ytMuted = false;

    /** 미디어 소리 끄기/되돌리기 (볼륨 값은 그대로 두고 음소거만) */
    private void setMuted(boolean on) {
        if (on == ytMuted) return;
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    on ? android.media.AudioManager.ADJUST_MUTE : android.media.AudioManager.ADJUST_UNMUTE, 0);
            ytMuted = on;
        } catch (Exception ignored) {}
    }

    /** 재생 중인 영상·소리를 멈춘다 (리모컨의 '일시정지' 버튼과 같다. 권한이 필요 없다) */
    private void pauseMedia() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null || !am.isMusicActive()) return;
            am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,
                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE));
            am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,
                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE));
        } catch (Exception ignored) {}
    }

    private void checkSplitScreen() {
        String bad = null, what = null, icon = "🚫", title = null;
        java.util.Set<String> pkgs = new java.util.HashSet<>();
        for (String k : resumedAt.keySet()) pkgs.add(k.substring(0, k.indexOf('/')));
        for (String pk : pkgs) {
            if (!onScreen(pk)) continue;
            if (pk.equals(fg) || pk.equals(getPackageName()) || IGNORE.contains(pk) || pk.equals(homePkg)) continue;
            if (YT_APPS.contains(pk)) {
                continue;   // 유튜브는 checkYtFloating()이 맡는다 (작은 창까지)
            } else if (isAiApp(pk) && sBlockAi) {
                bad = pk; what = "AI 앱 (화면 분할: " + Store.label(this, pk) + ")"; icon = "🤖"; title = "AI 앱은 선생님이 허용할 때만 쓸 수 있어요";
            } else if (sBlockGame && isGame(pk)) {
                bad = pk; what = "게임 (화면 분할: " + Store.label(this, pk) + ")"; icon = "🎮"; title = "수업 중에는 게임을 할 수 없어요";
            } else if (sAllowOnly && !allowedNow(pk) && !browsers.contains(pk)) {
                bad = pk; what = "허용하지 않은 앱 (화면 분할: " + Store.label(this, pk) + ")"; icon = "✅"; title = "지금은 선생님이 허용한 앱만 쓸 수 있어요";
            }
            if (bad != null) break;
        }
        if (bad == null) return;
        long now = System.currentTimeMillis();
        if (now - lastBlock < 2000) return;
        lastBlock = now;
        for (String k : keysOf(bad)) stoppedAt.put(k, now);   // 홈으로 보내면 화면 분할이 닫혀요. 다시 열면 다시 잡혀요
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {}
        event("🚫 " + what + " 차단");
        Overlay.MAIN.show(this, "block", icon, title, "화면 분할이나 팝업 창으로 열어도 막혀요", 4);
    }

    @SuppressWarnings("deprecation")
    private void detectForeground() {
        if (usm == null) return;
        long now = System.currentTimeMillis();
        // 안드로이드는 앱 전환 기록을 조금 늦게(앞선 시각으로) 적어 넣을 때가 있다.
        // 지난번 조회 시각부터만 읽으면 늦게 들어온 기록(예: 유튜브 열기)을 영영 놓치므로
        // 5초를 겹쳐 다시 읽고, 기록 시각으로 이미 본 것을 거른다.
        UsageEvents ev = usm.queryEvents(lastQuery - 5000, now);
        lastQuery = now;
        UsageEvents.Event e = new UsageEvents.Event();
        String top = null;
        long topTs = fgTs;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            int t = e.getEventType();
            String pk = e.getPackageName();
            if (pk == null) continue;
            long ts = e.getTimeStamp();
            String key = pk + "/" + e.getClassName();
            if (t == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                Long r = resumedAt.get(key);
                if (r == null || ts > r) resumedAt.put(key, ts);
                // 키보드·권한 창처럼 무시하는 화면이 뒤에 와도 그 앞의 진짜 앱을 놓치지 않는다
                if (!IGNORE.contains(pk) && ts > topTs) { topTs = ts; top = pk; }
            } else if (t == UsageEvents.Event.MOVE_TO_BACKGROUND) {   // 멈춤(pause): 작은 창이면 여기서 멈춘다
                Long pa = pausedAt.get(key);
                if (pa == null || ts > pa) pausedAt.put(key, ts);
                if (Build.VERSION.SDK_INT < 29) {
                    Long st = stoppedAt.get(key);
                    if (st == null || ts > st) stoppedAt.put(key, ts);
                }
            } else if (t == 23 /* ACTIVITY_STOPPED */ || t == 24 /* ACTIVITY_DESTROYED */) {
                Long st = stoppedAt.get(key);
                if (st == null || ts > st) stoppedAt.put(key, ts);
            }
        }
        if (top == null) return;
        fgTs = topTs;
        if (top.equals(fg)) return;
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
        } else if (isGame(top)) {
            if (activeNow() && !sBlockGame && !sAllowOnly) event("🎮 게임 사용: " + label);
        } else if (!top.equals(homePkg) && !browsers.contains(top)) {
            lastNormal = top;
        }
    }

    static boolean aiBlockOn() { return activeNow() && sBlockAi; }

    /** 허용 앱만 모드에서 지금 앱을 써도 되는지 */
    private boolean allowedNow(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (IGNORE.contains(pkg) || pkg.equals(getPackageName()) || pkg.equals(homePkg)) return true;
        if (linkPkg != null && pkg.equals(linkPkg)) return true;   // 선생님이 보낸 링크를 연 앱
        return sAllowSet.contains(pkg);
    }

    boolean isGame(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(homePkg)) return false;
        if (GAME_APPS.contains(pkg)) return true;
        Boolean c = gameCache.get(pkg);
        if (c != null) return c;
        boolean game = false;
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
            game = ai.category == ApplicationInfo.CATEGORY_GAME;
        } catch (Exception ignored) {}
        if (!game) {
            String label = Store.label(this, pkg).toLowerCase(Locale.ROOT);
            for (String k : GAME_KEYWORDS) if (label.contains(k)) { game = true; break; }
        }
        gameCache.put(pkg, game);
        return game;
    }

    private final Runnable sendTap = new Runnable() {
        @Override public void run() {
            java.io.File shot = CaptureService.snapshot(GuardService.this);
            Intent i = new Intent(GuardService.this, SubmitActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (shot != null) i.putExtra(SubmitActivity.EXTRA_SHOT, shot.getAbsolutePath());
            try { startActivity(i); } catch (Exception ignored) {}
        }
    };

    private final Runnable handTap = new Runnable() {
        @Override public void run() { raiseHand(); }
    };

    /** ✋ 질문: 선생님 화면에 알림 + 칸에 표시 */
    void raiseHand() {
        if (!activeNow() || !sHandOn) return;
        long now = System.currentTimeMillis();
        if (now - lastHand < 10_000) return;
        lastHand = now;
        handSentUntil = now + 8000;
        handPending = true;
        event("✋ 질문 있어요");
    }

    static boolean handOff() { return !sHandOn; }

    static boolean submitOn() { return sSubmitOn; }

    private boolean dexNow;

    /** 삼성 DeX가 켜져 있는지 (삼성 기기가 아니면 false) */
    private boolean dexOn() {
        try {
            android.content.res.Configuration c = getResources().getConfiguration();
            Class<?> k = c.getClass();
            int on = k.getField("SEM_DESKTOP_MODE_ENABLED").getInt(k);
            int cur = k.getField("semDesktopModeEnabled").getInt(c);
            if (on == cur) return true;
        } catch (Throwable ignored) {}
        try {
            android.app.UiModeManager um = (android.app.UiModeManager) getSystemService(UI_MODE_SERVICE);
            if (um != null && um.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_DESK) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    static boolean handSentRecently() {
        GuardService g = instance;
        return g != null && System.currentTimeMillis() < g.handSentUntil;
    }

    /** 주소창에서 게임 사이트를 읽었을 때 (메인 스레드) */
    void onGameSite(String domain) {
        if (!activeNow() || !browserFg) return;
        if (!sBlockGame && !sAllowOnly) { event("🎮 게임 사이트 사용: " + domain); return; }
        if (sLock) return;
        long now = System.currentTimeMillis();
        if (now - lastBlock < 2000) return;
        lastBlock = now;
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {}
        event("🎮 게임 사이트 차단: " + domain);
        Overlay.MAIN.show(this, "block", "🎮", "수업 중에는 게임을 할 수 없어요",
                domain + " · 브라우저를 닫고 수업 화면으로 돌아가세요", 4);
    }

    private long lastYtWebNote = 0;

    /** CaptureService가 브라우저 주소창에서 유튜브 주소를 읽었을 때 (크롬·삼성 인터넷으로 유튜브 보기) */
    void onYoutubeSite(String domain) {
        if (!activeNow() || !browserFg) return;
        long now = System.currentTimeMillis();
        if (!sBlockYt || ytAllowed) {
            if (now - lastYtWebNote > 60_000) { lastYtWebNote = now; event("▶ 유튜브 사이트 사용 (브라우저)"); }
            return;
        }
        if (sLock) return;
        if (now - lastBlock < 2000) return;
        lastBlock = now;
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {}
        event("🚫 유튜브 사이트 차단 (브라우저)");
        Overlay.MAIN.show(this, "block", "🚫", "수업 중에는 유튜브를 볼 수 없어요",
                "인터넷 창으로 들어가도 막혀요 · 수업 화면으로 돌아가세요", 4);
    }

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

    private void block(String what, String icon, String title) { block(what, icon, title, false); }

    /** pauseFirst: 영상을 먼저 멈추고 화면을 바꾼다. 재생 중에 화면을 바꾸면 유튜브가 작은 창(PIP)으로 바뀌기 때문 */
    private void block(String what, String icon, String title, boolean pauseFirst) {
        long now = System.currentTimeMillis();
        if (now - lastBlock < 2000) return;
        lastBlock = now;
        String backTo = null;
        Intent back = null;
        String target = linkPkg != null ? linkPkg : lastNormal;   // 선생님이 보낸 링크 화면이 있으면 그쪽으로
        if (target != null && sAllowOnly && !allowedNow(target)) target = null;
        if (target != null && target.equals(fg)) target = null;
        if (target != null) {
            back = getPackageManager().getLaunchIntentForPackage(target);
            if (back != null) backTo = target;
        }
        if (back == null) back = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        final Intent go = back;
        Runnable launch = new Runnable() {
            @Override public void run() {
                try {
                    startActivity(go);
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Exception ignored) {}
                }
            }
        };
        if (pauseFirst) {
            pauseMedia();
            main.postDelayed(launch, 500);
        } else {
            launch.run();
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

        // 선생님이 등록을 풀었는지(새 학년 준비·등록 해제) 5분마다 확인
        if (!Store.uidChanged(this) && now - lastRegCheck >= 5 * 60_000) {
            lastRegCheck = now;
            if (checkRegistrationGone()) return;
        }

        if (sessActive && now >= sessEndsAt) onSessionEnd();

        long every = sessActive ? Cfg.ACTIVE_POLL_MS : Cfg.IDLE_POLL_MS;
        if (now - lastPoll >= every) {
            lastPoll = now;
            pollSession();
        }

        if (sessActive && handPending) pushHand();
        if (sessActive && appsPending) pushApps();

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
            // 예전 버전에서 켜 둔 AI 사이트 차단(VPN)이 남아 있으면 끈다
            if (DnsVpnService.running) {
                try { startService(new Intent(GuardService.this, DnsVpnService.class).setAction(DnsVpnService.ACTION_STOP)); } catch (Exception ignored) {}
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
        sBlockGame = s.optBoolean("blockGame");
        sNoHand = s.optBoolean("noHand");
        sHandOn = s.optBoolean("handOn");
        sSubmitOn = s.optBoolean("submitOn");
        sAllowOnly = s.optBoolean("allowOnly");
        Set<String> allow = new HashSet<>();
        for (String a : s.optString("allowApps", "").split(",")) if (!a.trim().isEmpty()) allow.add(a.trim());
        sAllowSet = allow;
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
        JSONObject file = s.optJSONObject("file");
        if (file != null) {
            long ts = file.optLong("ts");
            if (ts > lastFileTs) {
                lastFileTs = ts;
                String to = file.optString("to", "all");
                boolean recent = System.currentTimeMillis() - ts < 10 * 60_000;
                if (recent && ("all".equals(to) || Arrays.asList(to.split(",")).contains(Store.num(this)))) {
                    fetchFile(file);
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
        lastFileTs = 0;
        appsPending = true;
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
        sAllowOnly = false;
        sBlockGame = false;
        sNoHand = false;
        sHandOn = false;
        sSubmitOn = false;
        main.post(new Runnable() {
            @Override public void run() {
                DnsVpnService.blockAiNow = false;
                CaptureService.live = false;
                Overlay.MAIN.hide();
                Overlay.CHIP.hide();
                Overlay.HAND.hide();
                Overlay.SEND.hide();
                Overlay.WARN.hide();
                Overlay.DIM.hide();
                setMuted(false);
                ytFloatSince = 0;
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
                    .put("dex", dexNow)
                    .put("perm", perm)
                    .put("ver", Store.version(this))
                    .put("model", Build.MODEL)
                    .put("ts", Fb.serverTs())
                    .put("seen", Fb.serverTs());
            Fb.db(this, "PATCH", statusPath(), st.toString());
            statusDirty = false;
            lastStatus = System.currentTimeMillis();
        } catch (Exception ignored) {
            lastStatus = System.currentTimeMillis() - Cfg.STATUS_MS + 5000;   // 5초 뒤 다시 시도
        }
    }

    /** 선생님이 보낸 자료를 나눠 받아 합친 뒤 화면에 띄운다 (별도 스레드). */
    private void fetchFile(final JSONObject meta) {
        final String id = meta.optString("id", "");
        final int chunks = meta.optInt("chunks", 0);
        final String name = meta.optString("name", "자료");
        final String type = meta.optString("type", "image");
        if (id.isEmpty() || chunks <= 0 || chunks > 60) return;
        final String cls = Store.cls(this);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    StringBuilder b64 = new StringBuilder();
                    for (int i = 0; i < chunks; i++) {
                        String part = Fb.getString(GuardService.this, "classes/" + cls + "/fileData/" + id + "/" + i);
                        if (part == null) throw new IllegalStateException("조각 " + i + " 없음");
                        b64.append(part);
                    }
                    byte[] data = android.util.Base64.decode(b64.toString(), android.util.Base64.DEFAULT);
                    java.io.File dir = new java.io.File(getCacheDir(), "files");
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                    String safe = name.replaceAll("[\\/:*?\"<>|]", "_");
                    final java.io.File f = new java.io.File(dir, id + "_" + safe);
                    java.io.FileOutputStream o = new java.io.FileOutputStream(f);
                    o.write(data);
                    o.close();
                    event("📎 자료 받음: " + name);
                    main.post(new Runnable() {
                        @Override public void run() {
                            try {
                                startActivity(new Intent(GuardService.this, FileViewerActivity.class)
                                        .putExtra(FileViewerActivity.EXTRA_PATH, f.getAbsolutePath())
                                        .putExtra(FileViewerActivity.EXTRA_NAME, name)
                                        .putExtra(FileViewerActivity.EXTRA_TYPE, type)
                                        .putExtra(FileViewerActivity.EXTRA_FROM, sessTeacher)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                            } catch (Exception ignored) {}
                        }
                    });
                } catch (Exception e) {
                    event("❌ 자료를 받지 못함: " + name);
                }
            }
        }).start();
    }

    private void pushHand() {
        try {
            Fb.db(this, "PATCH", statusPath(), new JSONObject().put("hand", Fb.serverTs()).toString());
            handPending = false;
        } catch (Exception ignored) {}
    }

    /** 이 태블릿에 깔린 앱 목록 (선생님이 '허용 앱'을 고를 때 씀). 수업마다 한 번. */
    private void pushApps() {
        try {
            JSONObject apps = new JSONObject();
            PackageManager pm = getPackageManager();
            for (ResolveInfo ri : pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName())) continue;
                apps.put(pkg.replace('.', ','), String.valueOf(ri.loadLabel(pm)));
            }
            Fb.db(this, "PATCH", statusPath(), new JSONObject().put("apps", apps).toString());
            appsPending = false;
        } catch (Exception ignored) {}
    }

    private void cachePin() {
        try {
            String h = Fb.getString(this, "config/pinHash");
            if (h != null) Store.setPinHash(this, h);
        } catch (Exception ignored) {}
    }

    private void pushSeen() {
        cachePin();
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

    private long lastRegCheck = 0;

    /**
     * 서버에서 이 태블릿의 등록(devices/{uid})이 지워졌으면 태블릿 안의 등록도 지우고
     * 등록 화면을 띄운다. 네트워크 오류일 때는 아무것도 하지 않는다.
     */
    private boolean checkRegistrationGone() {
        String r;
        try { r = Fb.db(this, "GET", "devices/" + Store.uid(this), null); }
        catch (Exception e) { return false; }
        if (r == null || !"null".equals(r.trim())) return false;
        Store.log(this, "🗓️ 선생님이 등록을 풀었어요 → 다시 등록해 주세요");
        if (sessActive) onSessionEnd();
        Store.clearStudent(this);
        updateNotif("등록이 풀렸어요. 앱을 열어 반·번호를 다시 등록해 주세요");
        main.post(new Runnable() {
            @Override public void run() {
                try {
                    startActivity(new Intent(GuardService.this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
                } catch (Exception ignored) {}
            }
        });
        return true;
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
