package kr.gangbuk.tabletcheck;

import android.app.Notification;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.WindowManager;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 관리 서비스: 1초마다 '사용 정보'로 지금 화면에 뜬 앱을 확인한다.
 * 유튜브 차단 시험이 켜져 있으면 유튜브 앱이 뜨는 즉시 홈으로 보내고 차단 화면을 띄운다.
 */
public class GuardService extends Service {

    static volatile boolean running;
    static GuardService instance;

    private static final Set<String> YT_APPS = new HashSet<>(Arrays.asList(
            "com.google.android.youtube",
            "com.google.android.apps.youtube.kids"));

    private static final Set<String> IGNORE = new HashSet<>(Arrays.asList(
            "com.android.systemui",
            "com.samsung.android.honeyboard",
            "com.google.android.inputmethod.latin",
            "com.sec.android.inputmethod",
            "android"));

    private final Handler h = new Handler(Looper.getMainLooper());
    private UsageStatsManager usm;
    private long lastQuery;
    private String fg = "";
    private String lastNormal = null;   // 유튜브를 열기 직전에 쓰던 앱
    private String homePkg = null;
    private long lastBlock;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            try { check(); } catch (Exception ignored) {}
            h.postDelayed(this, 1000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Notification n = Notif.make(this, "guard", "수업 관리",
                "수업 관리 실행 중 (시험용)", "유튜브 감지·잠금 화면 시험 중이에요",
                android.R.drawable.ic_lock_lock);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(1, n);
            }
        } catch (Exception e) {
            Store.log(this, "❌ 관리 서비스 시작 실패: " + e.getMessage());
            stopSelf();
            return;
        }
        usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        try {
            android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) homePkg = ri.activityInfo.packageName;
        } catch (Exception ignored) {}
        lastQuery = System.currentTimeMillis() - 10_000;
        running = true;
        instance = this;
        Store.log(this, "✅ 관리 서비스 시작");
        h.post(poll);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @SuppressWarnings("deprecation")
    private void check() {
        if (usm == null) return;
        long now = System.currentTimeMillis();
        UsageEvents ev = usm.queryEvents(lastQuery, now);
        lastQuery = now;
        UsageEvents.Event e = new UsageEvents.Event();
        String top = null;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            // MOVE_TO_FOREGROUND(=ACTIVITY_RESUMED): 화면 앞으로 나온 앱
            if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) top = e.getPackageName();
        }
        if (top != null && !IGNORE.contains(top) && !top.equals(fg)) {
            fg = top;
            boolean mine = top.equals(getPackageName());
            if (!mine) Store.log(this, "📱 " + Store.label(this, top));
            if (YT_APPS.contains(top)) {
                Store.log(this, "⚠️ 유튜브 앱 열림");
            } else if (!top.equals(homePkg)) {
                lastNormal = top;   // 돌아갈 앱으로 기억 (홈 화면·유튜브 제외)
            }
        }
        if (YT_APPS.contains(fg) && Store.blockOn(this)) block();
    }

    private void block() {
        long now = System.currentTimeMillis();
        if (now - lastBlock < 2000) return;
        lastBlock = now;

        // 유튜브를 열기 직전에 쓰던 앱으로 되돌리고, 없으면 홈 화면으로
        String backTo = null;
        Intent back = null;
        if (lastNormal != null) {
            back = getPackageManager().getLaunchIntentForPackage(lastNormal);
            if (back != null) backTo = lastNormal;
        }
        if (back == null) {
            back = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        }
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
        Store.log(this, "🚫 차단: 유튜브 앱 → " + where + "(으)로 돌아감");
        Overlay.show(this, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                "🚫", "수업 중에는 유튜브를 볼 수 없어요",
                backTo != null ? "하던 화면(" + where + ")으로 돌아갈게요" : "선생님 설정으로 차단되었어요", 3);
    }

    void showLock(int seconds) {
        Overlay.show(this, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                "🔒", "선생님이 태블릿을 잠갔어요", "앞을 봐 주세요", seconds);
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(poll);
        Overlay.hide();
        if (running) Store.log(this, "⛔ 관리 서비스 멈춤");
        running = false;
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
