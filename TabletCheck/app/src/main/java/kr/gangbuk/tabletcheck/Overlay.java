package kr.gangbuk.tabletcheck;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 다른 앱 위에 띄우는 화면.
 * MAIN: 잠금(계속 유지) / 차단 안내(몇 초 뒤 사라짐)
 * CHIP: 화면 위쪽 작은 표시 ("선생님이 화면을 보고 있어요"), 터치를 막지 않음
 */
final class Overlay {
    static final Overlay MAIN = new Overlay();
    static final Overlay CHIP = new Overlay();
    static final Overlay HAND = new Overlay();
    static final Overlay SEND = new Overlay();
    static final Overlay WARN = new Overlay();
    static final Overlay DIM = new Overlay();

    private static final Handler H = new Handler(Looper.getMainLooper());
    private View view;
    private WindowManager wm;
    private Runnable tick;
    private String key = "";

    private Overlay() {}

    String key() { return view == null ? "" : key; }

    /** seconds <= 0 이면 hide() 할 때까지 계속 보인다. */
    boolean show(Context ctx, String key, String icon, String title, final String sub, int seconds) {
        if (view != null && key.equals(this.key)) return true;
        hide();
        Context app = ctx.getApplicationContext();
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);

        LinearLayout box = new LinearLayout(app);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xF2111827);
        box.setClickable(true);   // 아래 화면 터치 막기
        box.addView(tv(app, icon, 72, 0xFFFFFFFF, false));
        box.addView(tv(app, title, 30, 0xFFFFFFFF, true));
        final TextView s = tv(app, sub, 18, 0xFFCBD5E1, false);
        box.addView(s);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        try {
            wm.addView(box, lp);
            view = box;
            this.key = key;
        } catch (Exception e) {
            view = null;
            return false;
        }
        if (seconds > 0) {
            final int[] left = {seconds};
            tick = new Runnable() {
                @Override public void run() {
                    if (view == null) return;
                    if (left[0] <= 0) { hide(); return; }
                    left[0]--;
                    H.postDelayed(this, 1000);
                }
            };
            H.post(tick);
        }
        return true;
    }

    /**
     * 화면 전체를 어둡게 덮지만 터치는 아래로 통과시킨다.
     * (팝업 창으로 띄운 유튜브는 앱이 닫을 수 없으니, 보이지 않게 덮고 학생이 직접 ✕로 닫게 한다.
     *  안드로이드는 불투명도 0.8이 넘는 덮개는 터치를 막아 버리므로 0.8 아래로 둔다.)
     */
    boolean dim(Context ctx, String key, String title, String sub) {
        String k = "dim:" + key;
        if (view != null && k.equals(this.key)) return true;
        hide();
        Context app = ctx.getApplicationContext();
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        LinearLayout box = new LinearLayout(app);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        box.setBackgroundColor(0xFF000000);
        box.setPadding(40, 90, 40, 0);
        box.addView(tv(app, title, 30, 0xFFFFFFFF, true));
        box.addView(tv(app, sub, 19, 0xFFFDE68A, false));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        lp.alpha = 0.78f;
        try {
            wm.addView(box, lp);
            view = box;
            this.key = k;
            return true;
        } catch (Exception e) {
            view = null;
            return false;
        }
    }

    boolean chip(Context ctx, String text) { return chipAt(ctx, text, 0xE6DC2626, 70); }

    /** 화면 위쪽(y px)에 뜨는 작은 안내. 터치를 막지 않는다 */
    boolean chipAt(Context ctx, String text, int color, int y) {
        String k = "chip:" + text;
        if (view != null && k.equals(key)) return true;
        hide();
        Context app = ctx.getApplicationContext();
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        TextView t = tv(app, text, 15, 0xFFFFFFFF, true);
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(60);
        t.setBackground(g);
        t.setPadding(36, 14, 36, 14);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = y;
        try {
            wm.addView(t, lp);
            view = t;
            key = k;
            return true;
        } catch (Exception e) {
            view = null;
            return false;
        }
    }

    /** 화면 오른쪽 가운데에 떠 있는 작은 버튼 (✋ 질문). 다른 앱 사용을 막지 않는다. */
    boolean button(Context ctx, String text, int color, final Runnable onTap) {
        return button(ctx, text, color, 0, onTap);
    }

    /** yOffset: 화면 가운데에서 아래로 얼마나 내릴지(px) */
    boolean button(Context ctx, String text, int color, int yOffset, final Runnable onTap) {
        String k = "btn:" + text + ":" + color + ":" + yOffset;
        if (view != null && k.equals(key)) return true;
        hide();
        Context app = ctx.getApplicationContext();
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        TextView t = tv(app, text, 16, 0xFFFFFFFF, true);
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(80);
        t.setBackground(g);
        t.setPadding(30, 22, 30, 22);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onTap.run(); }
        });
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        lp.x = 6;
        lp.y = yOffset;
        try {
            wm.addView(t, lp);
            view = t;
            key = k;
            return true;
        } catch (Exception e) {
            view = null;
            return false;
        }
    }

    void hide() {
        if (tick != null) { H.removeCallbacks(tick); tick = null; }
        if (view != null && wm != null) {
            try { wm.removeView(view); } catch (Exception ignored) {}
        }
        view = null;
        key = "";
    }

    private static TextView tv(Context c, String text, int sp, int color, boolean bold) {
        TextView v = new TextView(c);
        v.setText(text);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER);
        v.setPadding(40, 16, 40, 16);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }
}
