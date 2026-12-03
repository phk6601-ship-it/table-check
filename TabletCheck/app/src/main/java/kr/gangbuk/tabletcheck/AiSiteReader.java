package kr.gangbuk.tabletcheck;

import android.graphics.Bitmap;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.util.concurrent.TimeUnit;

/**
 * 수업 중 화면 사진에서 브라우저 주소창 부분의 글자를 읽어 AI 사이트 주소를 찾는다.
 * 글자 인식은 태블릿 안(ML Kit)에서만 하고, 읽은 글자는 어디에도 보내지 않는다.
 * (교육청 기기에서 VPN을 쓸 수 없어서 쓰는 방식)
 */
final class AiSiteReader {
    private TextRecognizer rec;

    /** 찾으면 사이트 주소, 없으면 null */
    String find(Bitmap b) throws Exception {
        if (rec == null) rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        Text t = Tasks.await(rec.process(InputImage.fromBitmap(b, 0)), 4, TimeUnit.SECONDS);
        return AiSites.match(t.getText());
    }

    void close() {
        if (rec != null) {
            try { rec.close(); } catch (Exception ignored) {}
            rec = null;
        }
    }
}
