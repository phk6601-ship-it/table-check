package kr.gangbuk.tabletcheck;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;

/**
 * 📤 선생님께 보내기 (과제 제출).
 * 사진 찍기 / 사진첩에서 고르기 / 방금 화면 중 하나를 골라 줄인 사진으로 보낸다.
 */
public class SubmitActivity extends Activity {

    static final String EXTRA_SHOT = "shot";
    private static final int REQ_CAMERA = 2001, REQ_PICK = 2002;
    private static final int MAX_SIDE = 1600;

    private ImageView preview;
    private TextView info;
    private Button sendBtn;
    private Bitmap picked;
    private String kind = "";
    private String cameraName;
    private boolean busy;

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(22), dp(20), dp(30));
        root.setBackgroundColor(0xFFFFFFFF);

        TextView t = new TextView(this);
        t.setText("📤 선생님께 보내기");
        t.setTextSize(26);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(0xFF111827);
        root.addView(t);
        TextView who = new TextView(this);
        who.setText(Store.who(this) + (GuardService.activeNow() ? " · " + GuardService.sessTeacher + " 선생님 수업" : ""));
        who.setTextSize(15);
        who.setTextColor(0xFF4B5563);
        root.addView(who);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(14), 0, dp(6));
        row.addView(big("📷 사진 찍기", new View.OnClickListener() { public void onClick(View v) { openCamera(); } }), weight());
        row.addView(big("🖼 사진첩에서 고르기", new View.OnClickListener() { public void onClick(View v) { openGallery(); } }), weight());
        final String shot = getIntent().getStringExtra(EXTRA_SHOT);
        if (shot != null && new File(shot).exists()) {
            row.addView(big("📱 방금 화면", new View.OnClickListener() { public void onClick(View v) { useFile(new File(shot), "화면"); } }), weight());
        }
        root.addView(row);

        info = new TextView(this);
        info.setText("보낼 것을 골라 주세요.");
        info.setTextSize(15);
        info.setTextColor(0xFF374151);
        info.setPadding(0, dp(6), 0, dp(6));
        root.addView(info);

        preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFFF3F4F6);
        g.setCornerRadius(dp(12));
        preview.setBackground(g);
        preview.setPadding(dp(6), dp(6), dp(6), dp(6));
        root.addView(preview, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.END);
        bottom.setPadding(0, dp(14), 0, 0);
        Button cancel = new Button(this);
        cancel.setText("취소");
        cancel.setAllCaps(false);
        cancel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); } });
        bottom.addView(cancel);
        sendBtn = new Button(this);
        sendBtn.setText("✅ 보내기");
        sendBtn.setAllCaps(false);
        sendBtn.setTextSize(18);
        sendBtn.setEnabled(false);
        sendBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { send(); } });
        bottom.addView(sendBtn);
        root.addView(bottom);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        if (!GuardService.activeNow()) {
            info.setText("지금은 수업 중이 아니라서 보낼 수 없어요. 선생님이 수업을 시작하면 보낼 수 있어요.");
        }
        if (shot != null && new File(shot).exists()) useFile(new File(shot), "화면");
    }

    private Button big(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
    }

    private void openCamera() {
        cameraName = "cam_" + System.currentTimeMillis() + ".jpg";
        Uri out = ShotProvider.uriFor(cameraName);
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        i.putExtra(MediaStore.EXTRA_OUTPUT, out);
        i.setClipData(ClipData.newRawUri("", out));
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(i, REQ_CAMERA); }
        catch (Exception e) { toast("카메라를 열 수 없어요."); }
    }

    private void openGallery() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        try { startActivityForResult(Intent.createChooser(i, "사진 고르기"), REQ_PICK); }
        catch (Exception e) { toast("사진첩을 열 수 없어요."); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK) return;
        if (req == REQ_CAMERA && cameraName != null) {
            useFile(new File(ShotProvider.dir(this), cameraName), "사진");
        } else if (req == REQ_PICK && data != null && data.getData() != null) {
            useUri(data.getData());
        }
    }

    private void useFile(File f, String k) {
        try {
            Bitmap b = decode(Uri.fromFile(f), f);
            setPicked(b, k);
        } catch (Exception e) {
            toast("사진을 열 수 없어요.");
        }
    }

    private void useUri(Uri u) {
        try {
            setPicked(decode(u, null), "사진첩");
        } catch (Exception e) {
            toast("사진을 열 수 없어요.");
        }
    }

    private void setPicked(Bitmap b, String k) {
        if (b == null) { toast("사진을 열 수 없어요."); return; }
        picked = b;
        kind = k;
        preview.setImageBitmap(b);
        info.setText("이걸 보낼까요? (" + k + ")");
        sendBtn.setEnabled(GuardService.activeNow());
    }

    /** 긴 변이 MAX_SIDE를 넘지 않게 줄이고, 카메라 사진의 회전 정보를 반영한다. */
    private Bitmap decode(Uri u, File f) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream is = open(u, f)) { BitmapFactory.decodeStream(is, null, o); }
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap b;
        try (InputStream is = open(u, f)) { b = BitmapFactory.decodeStream(is, null, o2); }
        if (b == null) return null;
        int rot = 0;
        try (InputStream is = open(u, f)) {
            int ori = new ExifInterface(is).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (ori == ExifInterface.ORIENTATION_ROTATE_90) rot = 90;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_180) rot = 180;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_270) rot = 270;
        } catch (Exception ignored) {}
        float sc = Math.min(1f, (float) MAX_SIDE / Math.max(b.getWidth(), b.getHeight()));
        if (rot != 0 || sc < 1f) {
            Matrix m = new Matrix();
            m.postScale(sc, sc);
            m.postRotate(rot);
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        }
        return b;
    }

    private InputStream open(Uri u, File f) throws Exception {
        return f != null ? new java.io.FileInputStream(f) : getContentResolver().openInputStream(u);
    }

    private static byte[] jpeg(Bitmap b, int q) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, q, o);
        return o.toByteArray();
    }

    private void send() {
        if (busy || picked == null) return;
        if (!GuardService.activeNow() || !Store.registered(this)) { toast("수업 중일 때만 보낼 수 있어요."); return; }
        busy = true;
        sendBtn.setEnabled(false);
        info.setText("보내는 중…");
        final Bitmap b = picked;
        final String k = kind;
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                try {
                    byte[] j = jpeg(b, 72);
                    Bitmap s = b;
                    if (j.length > 900_000) {   // 너무 크면 한 번 더 줄이기
                        float sc = 1280f / Math.max(b.getWidth(), b.getHeight());
                        if (sc < 1f) s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * sc), Math.round(b.getHeight() * sc), true);
                        j = jpeg(s, 62);
                    }
                    long sid = GuardService.sessionId();
                    JSONObject o = new JSONObject()
                            .put("sid", sid)
                            .put("name", Store.name(SubmitActivity.this))
                            .put("kind", k)
                            .put("w", s.getWidth()).put("h", s.getHeight())
                            .put("img", Base64.encodeToString(j, Base64.NO_WRAP))
                            .put("ts", Fb.serverTs());
                    Fb.db(SubmitActivity.this, "POST",
                            "classes/" + Store.cls(SubmitActivity.this) + "/subs/" + sid + "/" + Store.num(SubmitActivity.this),
                            o.toString());
                    GuardService g = GuardService.instance;
                    if (g != null) g.event("📤 과제 제출 (" + k + ")");
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String fe = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        busy = false;
                        if (fe == null) {
                            toast("선생님께 보냈어요! ✅");
                            finish();
                        } else {
                            info.setText("보내지 못했어요. 와이파이를 확인하고 다시 눌러 주세요.");
                            sendBtn.setEnabled(true);
                        }
                    }
                });
            }
        }).start();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
