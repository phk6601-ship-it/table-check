package kr.gangbuk.tabletcheck;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 접근성 서비스: 지금 화면에 뜬 앱 감지, 유튜브 앱/사이트 차단(시험 스위치가 켜졌을 때만),
 * 브라우저 주소창 읽기, 잠금 화면 띄우기.
 */
public class WatchService extends AccessibilityService {

    static WatchService instance;

    private static final Set<String> YT_APPS = new HashSet<>(Arrays.asList(
            "com.google.android.youtube",
            "com.google.android.apps.youtube.kids"));

    // 브라우저 패키지 → 주소창 view id
    private static final String[][] URL_BARS = {
            {"com.android.chrome", "com.android.chrome:id/url_bar"},
            {"com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser:id/location_bar_edit_text"},
            {"com.sec.android.app.sbrowser.beta", "com.sec.android.app.sbrowser.beta:id/location_bar_edit_text"},
            {"com.naver.whale", "com.naver.whale:id/url_bar"},
            {"com.microsoft.emmx", "com.microsoft.emmx:id/url_bar"},
    };

    // 기록할 필요 없는 화면(상단바, 키보드 등)
    private static final Set<String> IGNORE = new HashSet<>(Arrays.asList(
            "com.android.systemui",
            "com.samsung.android.honeyboard",
            "com.google.android.inputmethod.latin",
            "com.sec.android.inputmethod",
            "android"));

    private String lastPkg = "";
    private String lastUrl = "";
    private long lastBlock = 0;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Store.log(this, "✅ 접근성 서비스 켜짐");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getPackageName() == null) return;
        String pkg = e.getPackageName().toString();
        if (IGNORE.contains(pkg) || pkg.equals(getPackageName())) return;

        boolean blockOn = Store.blockOn(this);

        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !pkg.equals(lastPkg)) {
            lastPkg = pkg;
            Store.log(this, "📱 " + Store.label(this, pkg));
            if (YT_APPS.contains(pkg)) Store.log(this, "⚠️ 유튜브 앱 열림");
        }

        if (YT_APPS.contains(pkg) && blockOn) {
            block("유튜브 앱");
            return;
        }

        String barId = urlBarId(pkg);
        if (barId != null) {
            String url = readUrl(barId);
            if (url != null && !url.isEmpty()) {
                boolean yt = isYoutubeUrl(url);
                if (!url.equals(lastUrl)) {
                    lastUrl = url;
                    Store.log(this, (yt ? "⚠️ 유튜브 사이트: " : "🌐 ") + shorten(url));
                }
                if (yt && blockOn) block("유튜브 사이트");
            }
        }
    }

    private void block(String what) {
        long now = System.currentTimeMillis();
        if (now - lastBlock < 1500) return;
        lastBlock = now;
        performGlobalAction(GLOBAL_ACTION_HOME);
        Store.log(this, "🚫 차단: " + what);
        Overlay.show(this, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                "🚫", "수업 중에는 유튜브를 볼 수 없어요", "선생님 설정으로 차단되었어요", 3);
    }

    void showLock(int seconds) {
        Overlay.show(this, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                "🔒", "선생님이 태블릿을 잠갔어요", "앞을 봐 주세요", seconds);
    }

    private static String urlBarId(String pkg) {
        for (String[] b : URL_BARS) if (b[0].equals(pkg)) return b[1];
        return null;
    }

    private String readUrl(String viewId) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        List<AccessibilityNodeInfo> list = root.findAccessibilityNodeInfosByViewId(viewId);
        if (list == null || list.isEmpty()) return null;
        AccessibilityNodeInfo n = list.get(0);
        if (n.isFocused()) return null; // 주소를 입력하는 중이면 무시
        CharSequence t = n.getText();
        return t == null ? null : t.toString().trim();
    }

    private static boolean isYoutubeUrl(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        return u.contains("youtube.com") || u.contains("youtu.be");
    }

    private static String shorten(String s) {
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    @Override
    public void onInterrupt() {}

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        Overlay.hide();
        Store.log(this, "⛔ 접근성 서비스 꺼짐");
        super.onDestroy();
    }
}
