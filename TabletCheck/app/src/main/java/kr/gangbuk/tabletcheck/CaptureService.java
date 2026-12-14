package kr.gangbuk.tabletcheck;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * 수업 중 화면 사진.
 * - 평소: 10초마다 작은 사진(긴 변 480px)을 선생님께
 * - 선생님이 이 학생 화면을 열면(live): 1초마다 선명한 사진(긴 변 1080px)
 * - 브라우저를 쓰는 중이면 2.5초마다 주소창 글자를 읽어 AI 사이트를 찾음 (태블릿 안에서만 처리)
 * 수업이 끝나면 GuardService가 멈춘다.
 */
public class CaptureService extends Service {

    static volatile boolean running;
    static volatile boolean live;
    private static CaptureService instance;

    static final int THUMB_MS = 10_000, LIVE_MS = 1_000;
    static final int CAP_LONG = 1600, LIVE_LONG = 1080, THUMB_LONG = 480;
    static final int OCR_MS = 2500;

    private MediaProjection mp;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread ht;
    private Handler bg;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final Object lock = new Object();
    private byte[] frame;
    private int rowStride, pixelStride, cw, ch;
    private boolean hasFrame;
    private long lastCopy, lastThumb, lastOcr;
    private AiSiteReader reader2;
    private int lastThumbHash;

    @Override
    @SuppressWarnings("deprecation")
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i == null || running) return START_NOT_STICKY;
        Notification n = Notif.make(this, "capture", "화면 공유", "수업 화면 공유 중",
                "수업이 끝나면 자동으로 멈춰요", android.R.drawable.ic_menu_camera);
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else startForeground(2, n);

            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            Intent data = i.getParcelableExtra("data");
            mp = mpm.getMediaProjection(i.getIntExtra("code", 0), data);
            if (mp == null) throw new IllegalStateException("허용 정보 없음");

            ht = new HandlerThread("capture");
            ht.start();
            bg = new Handler(ht.getLooper());
            mp.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() {
                    main.post(new Runnable() { public void run() { stopSelf(); } });
                }
            }, main);

            DisplayMetrics dm = new DisplayMetrics();
            ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            float sc = Math.min(1f, (float) CAP_LONG / Math.max(dm.widthPixels, dm.heightPixels));
            cw = Math.max(2, Math.round(dm.widthPixels * sc)) & ~1;
            ch = Math.max(2, Math.round(dm.heightPixels * sc)) & ~1;
            int dpi = Math.max(80, Math.round(dm.densityDpi * sc));

            reader = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override public void onImageAvailable(ImageReader r) { grab(r); }
            }, bg);
            vd = mp.createVirtualDisplay("class-guard", cw, ch, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
            running = true;
            instance = this;
            lastThumb = 0;
            lastThumbHash = 0;
            Store.log(this, "📸 화면 공유 시작");
            bg.postDelayed(snap, 1500);
        } catch (Exception e) {
            Store.log(this, "❌ 화면 공유 시작 실패: " + e.getMessage());
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void grab(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            long t = SystemClock.uptimeMillis();
            if (t - lastCopy < 400) return;
            lastCopy = t;
            Image.Plane p = img.getPlanes()[0];
            ByteBuffer buf = p.getBuffer();
            int len = buf.remaining();
            synchronized (lock) {
                if (frame == null || frame.length < len) frame = new byte[len];
                buf.get(frame, 0, len);
                rowStride = p.getRowStride();
                pixelStride = p.getPixelStride();
                hasFrame = true;
            }
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    private Bitmap currentBitmap() { return region(0, ch); }

    /**
     * 학생이 태블릿을 세로·가로로 돌리면 화면 크기를 다시 맞춘다.
     * (처음 크기 그대로 두면 돌린 화면이 작게 들어가고 양옆이 까맣게 보여요)
     */
    private void checkRotation() {
        if (vd == null || mp == null) return;
        try {
            DisplayMetrics dm = new DisplayMetrics();
            ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            boolean landNow = dm.widthPixels >= dm.heightPixels;
            if (landNow == (cw >= ch)) return;
            float sc = Math.min(1f, (float) CAP_LONG / Math.max(dm.widthPixels, dm.heightPixels));
            int nw = Math.max(2, Math.round(dm.widthPixels * sc)) & ~1;
            int nh = Math.max(2, Math.round(dm.heightPixels * sc)) & ~1;
            int dpi = Math.max(80, Math.round(dm.densityDpi * sc));
            ImageReader nr = ImageReader.newInstance(nw, nh, PixelFormat.RGBA_8888, 2);
            nr.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override public void onImageAvailable(ImageReader r) { grab(r); }
            }, bg);
            ImageReader old = reader;
            synchronized (lock) {
                cw = nw; ch = nh;
                hasFrame = false;
            }
            vd.resize(nw, nh, dpi);
            vd.setSurface(nr.getSurface());
            reader = nr;
            if (old != null) try { old.close(); } catch (Exception ignored) {}
            lastThumbHash = 0;
        } catch (Exception ignored) {}
    }

    /** 최근 화면 중 y0~y1 줄만 비트맵으로 */
    private Bitmap region(int y0, int y1) {
        synchronized (lock) {
            if (!hasFrame) return null;
            y0 = Math.max(0, y0);
            y1 = Math.min(ch, y1);
            int h = y1 - y0;
            if (h <= 0) return null;
            int[] px = new int[cw * h];
            for (int y = 0; y < h; y++) {
                int row = (y0 + y) * rowStride;
                for (int x = 0; x < cw; x++) {
                    int o = row + x * pixelStride;
                    if (o + 2 >= frame.length) break;
                    px[y * cw + x] = 0xFF000000 | ((frame[o] & 0xFF) << 16) | ((frame[o + 1] & 0xFF) << 8) | (frame[o + 2] & 0xFF);
                }
            }
            return Bitmap.createBitmap(px, cw, h, Bitmap.Config.ARGB_8888);
        }
    }

    /** 브라우저를 쓰는 중이면 주소창이 있는 위·아래 띠만 읽어서 AI 사이트 주소를 찾는다. */
    private void checkAiSite() {
        long now = System.currentTimeMillis();
        if (now - lastOcr < OCR_MS || !GuardService.browserFg) return;
        lastOcr = now;
        Bitmap top = region(0, Math.round(ch * 0.22f));
        Bitmap bottom = region(Math.round(ch * 0.86f), ch);
        if (top == null) return;
        try {
            if (reader2 == null) reader2 = new AiSiteReader();
            String text = reader2.readText(top);
            String ai = AiSites.match(text), game = AiSites.matchGame(text), yt = AiSites.matchYoutube(text);
            if (ai == null && game == null && yt == null && bottom != null) {
                text = reader2.readText(bottom);   // 주소창이 아래에 있는 브라우저(삼성 인터넷 설정)
                ai = AiSites.match(text);
                game = AiSites.matchGame(text);
                yt = AiSites.matchYoutube(text);
            }
            final String fa = ai, fg = game, fy = yt;
            if (fa != null || fg != null || fy != null) {
                main.post(new Runnable() {
                    @Override public void run() {
                        GuardService g = GuardService.instance;
                        if (g == null) return;
                        if (fa != null) g.onAiSite(fa);
                        else if (fg != null) g.onGameSite(fg);
                        else g.onYoutubeSite(fy);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /** 📤 제출용: 지금 화면을 사진 파일로 (화면 공유 중일 때만) */
    static java.io.File snapshot(Context c) {
        CaptureService s = instance;
        if (s == null || !running) return null;
        try {
            Bitmap b = s.currentBitmap();
            if (b == null) return null;
            java.io.File f = new java.io.File(ShotProvider.dir(c), "screen_" + System.currentTimeMillis() + ".jpg");
            java.io.FileOutputStream o = new java.io.FileOutputStream(f);
            b.compress(Bitmap.CompressFormat.JPEG, 85, o);
            o.close();
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] jpeg(Bitmap b, int longSide, int quality) {
        Bitmap s = b;
        int l = Math.max(b.getWidth(), b.getHeight());
        if (l > longSide) {
            float sc = (float) longSide / l;
            s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * sc), Math.round(b.getHeight() * sc), true);
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        s.compress(Bitmap.CompressFormat.JPEG, quality, o);
        return o.toByteArray();
    }

    private final Runnable snap = new Runnable() {
        @Override public void run() {
            long started = SystemClock.uptimeMillis();
            try {
                checkRotation();
                if (GuardService.activeNow() && Store.registered(CaptureService.this)) {
                    checkAiSite();
                    long nowT = System.currentTimeMillis();
                    boolean needFull = live || nowT - lastThumb >= THUMB_MS;
                    Bitmap b = needFull ? currentBitmap() : null;
                    if (b != null) {
                        String base = "classes/" + Store.cls(CaptureService.this) + "/";
                        String num = Store.num(CaptureService.this);
                        long now = System.currentTimeMillis();
                        if (live) {
                            byte[] j = jpeg(b, LIVE_LONG, 55);
                            JSONObject o = new JSONObject()
                                    .put("img", Base64.encodeToString(j, Base64.NO_WRAP))
                                    .put("ts", Fb.serverTs());
                            Fb.db(CaptureService.this, "PUT", base + "live/" + num, o.toString());
                        }
                        if (now - lastThumb >= THUMB_MS) {
                            lastThumb = now;
                            byte[] j = jpeg(b, THUMB_LONG, 50);
                            int h = Arrays.hashCode(j);
                            if (h != lastThumbHash) {
                                lastThumbHash = h;
                                JSONObject o = new JSONObject()
                                        .put("img", Base64.encodeToString(j, Base64.NO_WRAP))
                                        .put("ts", Fb.serverTs());
                                Fb.db(CaptureService.this, "PUT", base + "thumbs/" + num, o.toString());
                            } else {
                                Fb.db(CaptureService.this, "PATCH", base + "thumbs/" + num,
                                        new JSONObject().put("ts", Fb.serverTs()).toString());
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            if (running && bg != null) {
                long spent = SystemClock.uptimeMillis() - started;
                long wait = live ? Math.max(200, LIVE_MS - spent) : 1000;
                bg.postDelayed(this, wait);
            }
        }
    };

    @Override
    public void onDestroy() {
        boolean was = running;
        running = false;
        live = false;
        instance = null;
        if (bg != null) bg.removeCallbacks(snap);
        try { if (vd != null) vd.release(); } catch (Exception ignored) {}
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        try { if (mp != null) mp.stop(); } catch (Exception ignored) {}
        if (ht != null) ht.quitSafely();
        if (reader2 != null) reader2.close();
        vd = null; reader = null; mp = null; bg = null; reader2 = null;
        if (was) {
            Store.log(this, "⏹ 화면 공유 멈춤");
            GuardService g = GuardService.instance;
            if (g != null && GuardService.activeNow()) g.event("⚠️ 화면 공유가 꺼짐");
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
