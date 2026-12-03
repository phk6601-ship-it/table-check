package kr.gangbuk.tabletcheck;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** 선생님이 보낸 자료(이미지·PDF)를 보여 주고, 원하면 태블릿에 저장한다. */
public class FileViewerActivity extends Activity {

    static final String EXTRA_PATH = "path", EXTRA_NAME = "name", EXTRA_TYPE = "type", EXTRA_FROM = "from";
    private static final int MAX_PAGES = 40;

    private File file;
    private String name, type;

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        file = new File(getIntent().getStringExtra(EXTRA_PATH));
        name = getIntent().getStringExtra(EXTRA_NAME);
        type = getIntent().getStringExtra(EXTRA_TYPE);
        String from = getIntent().getStringExtra(EXTRA_FROM);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF111827);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(10), dp(10), dp(10));
        bar.setBackgroundColor(0xFF1F2937);
        TextView title = new TextView(this);
        title.setText("📎 " + (from == null || from.isEmpty() ? "" : from + " 선생님 · ") + name);
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button save = new Button(this);
        save.setText("💾 태블릿에 저장");
        save.setAllCaps(false);
        save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { saveToTablet(); } });
        bar.addView(save);
        Button close = new Button(this);
        close.setText("닫기");
        close.setAllCaps(false);
        close.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); } });
        bar.addView(close);
        root.addView(bar);

        ScrollView sv = new ScrollView(this);
        LinearLayout pages = new LinearLayout(this);
        pages.setOrientation(LinearLayout.VERTICAL);
        pages.setPadding(dp(8), dp(8), dp(8), dp(24));
        sv.addView(pages);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        int width = getResources().getDisplayMetrics().widthPixels - dp(16);
        try {
            if ("pdf".equals(type)) showPdf(pages, width);
            else showImage(pages, width);
        } catch (Exception e) {
            TextView t = new TextView(this);
            t.setText("자료를 열 수 없어요: " + e.getMessage());
            t.setTextColor(Color.WHITE);
            pages.addView(t);
        }
    }

    private void showImage(LinearLayout pages, int width) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), o);
        int sample = 1;
        while (o.outWidth / (sample * 2) >= width) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap bm = BitmapFactory.decodeFile(file.getAbsolutePath(), o);
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setImageBitmap(bm);
        pages.addView(iv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void showPdf(LinearLayout pages, int width) throws Exception {
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer r = new PdfRenderer(pfd);
        int n = Math.min(r.getPageCount(), MAX_PAGES);
        for (int i = 0; i < n; i++) {
            PdfRenderer.Page p = r.openPage(i);
            int w = Math.min(width, 1800);
            int h = Math.round((float) w * p.getHeight() / p.getWidth());
            Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);
            p.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            p.close();
            ImageView iv = new ImageView(this);
            iv.setAdjustViewBounds(true);
            iv.setImageBitmap(bm);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            pages.addView(iv, lp);
        }
        if (r.getPageCount() > MAX_PAGES) {
            TextView t = new TextView(this);
            t.setText("(" + MAX_PAGES + "쪽까지만 보여요. 전체는 '태블릿에 저장' 후 열어 보세요.)");
            t.setTextColor(0xFFCBD5E1);
            pages.addView(t);
        }
        r.close();
        pfd.close();
    }

    private void saveToTablet() {
        try {
            String mime = "pdf".equals(type) ? "application/pdf" : guessImageMime(name);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                Uri col;
                if ("pdf".equals(type)) {
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/수업자료");
                    col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                } else {
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/수업자료");
                    col = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                }
                ContentResolver cr = getContentResolver();
                Uri out = cr.insert(col, v);
                if (out == null) throw new IllegalStateException("저장 공간을 열 수 없어요");
                try (OutputStream os = cr.openOutputStream(out); InputStream is = new FileInputStream(file)) {
                    copy(is, os);
                }
                toast("저장했어요: " + ("pdf".equals(type) ? "다운로드" : "사진첩") + " > 수업자료");
            } else {
                File dir = getExternalFilesDir("pdf".equals(type) ? Environment.DIRECTORY_DOWNLOADS : Environment.DIRECTORY_PICTURES);
                File out = new File(dir, name);
                try (OutputStream os = new FileOutputStream(out); InputStream is = new FileInputStream(file)) {
                    copy(is, os);
                }
                toast("저장했어요: " + out.getAbsolutePath());
            }
        } catch (Exception e) {
            toast("저장하지 못했어요: " + e.getMessage());
        }
    }

    private static String guessImageMime(String n) {
        String l = n == null ? "" : n.toLowerCase(java.util.Locale.ROOT);
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".webp")) return "image/webp";
        if (l.endsWith(".gif")) return "image/gif";
        return "image/jpeg";
    }

    private static void copy(InputStream is, OutputStream os) throws java.io.IOException {
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
