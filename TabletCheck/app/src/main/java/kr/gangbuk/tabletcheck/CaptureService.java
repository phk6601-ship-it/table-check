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
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * 10초마다 작은 화면 사진(긴 변 480px JPEG)을 만든다.
 * 시험용이라 사진은 이 태블릿 안(앱 전용 폴더)에만 저장하고 밖으로 보내지 않는다.
 */
public class CaptureService extends Service {

    static volatile boolean running;
    static volatile long lastTs;
    static volatile int lastBytes;
    static volatile int count;

    static final int INTERVAL_MS = 10_000;
    static final int LONG_SIDE = 480;

    private MediaProjection mp;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread ht;
    private Handler bg;
    private final Handler main = new Handler(Looper.getMainLooper());

    // 가장 최근 화면(복사본)
    private final Object lock = new Object();
    private byte[] frame;
    private int frameRowStride, framePixelStride, cw, ch;
    private boolean hasFrame;
    private long lastCopy;

    static File photoFile(Context c) { return new File(c.getFilesDir(), "last.jpg"); }

    @Override
    @SuppressWarnings("deprecation")
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i == null || running) return START_NOT_STICKY;

        Notification n = Notif.make(this, "capture", "화면 사진",
                "화면 사진 시험 중", "10초마다 작은 화면 사진을 만들어요 (태블릿 안에만 저장)",
                android.R.drawable.ic_menu_camera);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(2, n);
            }

            int code = i.getIntExtra("code", 0);
            Intent data = i.getParcelableExtra("data");
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mp = mpm.getMediaProjection(code, data);
            if (mp == null) throw new IllegalStateException("허용 정보가 없어요");

            ht = new HandlerThread("capture");
            ht.start();
            bg = new Handler(ht.getLooper());

            // 안드로이드 14부터: 캡처 시작 전에 콜백 등록 필수
            mp.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { main.post(new Runnable() { public void run() { stopSelf(); } }); }
            }, main);

            DisplayMetrics dm = new DisplayMetrics();
            ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            float sc = (float) LONG_SIDE / Math.max(dm.widthPixels, dm.heightPixels);
            cw = Math.max(2, Math.round(dm.widthPixels * sc)) & ~1;
            ch = Math.max(2, Math.round(dm.heightPixels * sc)) & ~1;
            int dpi = Math.max(80, Math.round(dm.densityDpi * sc));

            reader = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override public void onImageAvailable(ImageReader r) { grab(r); }
            }, bg);
            vd = mp.createVirtualDisplay("tabletcheck-capture", cw, ch, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);

            running = true;
            count = 0;
            Store.log(this, "📸 화면 사진 시험 시작 (10초마다, " + cw + "×" + ch + ")");
            bg.postDelayed(snap, 2000);
        } catch (Exception e) {
            Store.log(this, "❌ 화면 사진 시작 실패: " + e.getMessage());
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    /** 화면이 바뀔 때마다 들어오는 프레임 중 0.5초에 한 번만 복사해 둔다. */
    private void grab(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            long t = SystemClock.uptimeMillis();
            if (t - lastCopy < 500) return;
            lastCopy = t;
            Image.Plane p = img.getPlanes()[0];
            ByteBuffer buf = p.getBuffer();
            int len = buf.remaining();
            synchronized (lock) {
                if (frame == null || frame.length < len) frame = new byte[len];
                buf.get(frame, 0, len);
                frameRowStride = p.getRowStride();
                framePixelStride = p.getPixelStride();
                hasFrame = true;
            }
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
        }
    }

    private final Runnable snap = new Runnable() {
        @Override public void run() {
            try {
                Bitmap b = null;
                synchronized (lock) {
                    if (hasFrame) {
                        int[] px = new int[cw * ch];
                        for (int y = 0; y < ch; y++) {
                            int row = y * frameRowStride;
                            for (int x = 0; x < cw; x++) {
                                int o = row + x * framePixelStride;
                                if (o + 2 >= frame.length) break;
                                px[y * cw + x] = 0xFF000000
                                        | ((frame[o] & 0xFF) << 16)
                                        | ((frame[o + 1] & 0xFF) << 8)
                                        | (frame[o + 2] & 0xFF);
                            }
                        }
                        b = Bitmap.createBitmap(px, cw, ch, Bitmap.Config.ARGB_8888);
                    }
                }
                if (b != null) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    b.compress(Bitmap.CompressFormat.JPEG, 50, o);
                    byte[] jpg = o.toByteArray();
                    File tmp = new File(getFilesDir(), "last.tmp");
                    FileOutputStream f = new FileOutputStream(tmp);
                    f.write(jpg);
                    f.close();
                    //noinspection ResultOfMethodCallIgnored
                    tmp.renameTo(photoFile(CaptureService.this));
                    lastBytes = jpg.length;
                    lastTs = System.currentTimeMillis();
                    count++;
                    if (count == 1 || count % 6 == 0) {
                        Store.log(CaptureService.this, "📸 사진 " + count + "장째 (" + (jpg.length / 1024) + "KB)");
                    }
                }
            } catch (Exception e) {
                Store.log(CaptureService.this, "❌ 사진 만들기 실패: " + e.getMessage());
            }
            if (running && bg != null) bg.postDelayed(this, INTERVAL_MS);
        }
    };

    @Override
    public void onDestroy() {
        boolean was = running;
        running = false;
        if (bg != null) bg.removeCallbacks(snap);
        try { if (vd != null) vd.release(); } catch (Exception ignored) {}
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        try { if (mp != null) mp.stop(); } catch (Exception ignored) {}
        if (ht != null) ht.quitSafely();
        vd = null; reader = null; mp = null; bg = null;
        if (was) Store.log(this, "⏹ 화면 사진 시험 멈춤");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
