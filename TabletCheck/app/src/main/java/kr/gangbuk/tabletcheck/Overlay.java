package kr.gangbuk.tabletcheck;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 화면 전체를 덮는 안내 화면(잠금 / 차단). 시험용이라 정해진 초가 지나면 자동으로 사라진다. */
final class Overlay {
    private static View view;
    private static WindowManager wm;
    private static Runnable tick;
    private static final Handler H = new Handler(Looper.getMainLooper());

    private Overlay() {}

    static boolean show(Context ctx, int type, String icon, String title, final String sub, int seconds) {
        hide();
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xF2111827);
        box.setClickable(true); // 아래 화면 터치 막기

        box.addView(tv(ctx, icon, 72, 0xFFFFFFFF, false));
        box.addView(tv(ctx, title, 30, 0xFFFFFFFF, true));
        final TextView s = tv(ctx, sub, 18, 0xFFCBD5E1, false);
        box.addView(s);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        try {
            wm.addView(box, lp);
            view = box;
        } catch (Exception e) {
            view = null;
            return false;
        }

        final int[] left = {seconds};
        tick = new Runnable() {
            @Override public void run() {
                if (view == null) return;
                if (left[0] <= 0) { hide(); return; }
                s.setText(sub + "\n\n(" + left[0] + "초 뒤 자동 해제 · 시험용)");
                left[0]--;
                H.postDelayed(this, 1000);
            }
        };
        H.post(tick);
        return true;
    }

    static void hide() {
        if (tick != null) { H.removeCallbacks(tick); tick = null; }
        if (view != null && wm != null) {
            try { wm.removeView(view); } catch (Exception ignored) {}
        }
        view = null;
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
