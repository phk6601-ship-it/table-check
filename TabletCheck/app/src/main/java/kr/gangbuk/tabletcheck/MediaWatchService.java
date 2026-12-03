package kr.gangbuk.tabletcheck;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 알림 접근 권한으로 '지금 재생 중'(미디어 세션) 정보를 읽는다.
 * 유튜브 앱·브라우저에서 영상이 재생되면 제목과 채널명이 들어온다.
 * 알림 내용 자체(카톡 메시지 등)는 읽지 않는다.
 */
public class MediaWatchService extends NotificationListenerService {

    private MediaSessionManager msm;
    private final Map<MediaSession.Token, MediaController> controllers = new HashMap<>();
    private final Map<MediaSession.Token, MediaController.Callback> callbacks = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private String last = "";

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            new MediaSessionManager.OnActiveSessionsChangedListener() {
                @Override public void onActiveSessionsChanged(List<MediaController> list) { attach(list); }
            };

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Store.log(this, "✅ 알림 접근 켜짐");
        try {
            msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            ComponentName me = new ComponentName(this, MediaWatchService.class);
            msm.addOnActiveSessionsChangedListener(sessionsListener, me, main);
            attach(msm.getActiveSessions(me));
        } catch (Exception e) {
            Store.log(this, "재생 정보 읽기 실패: " + e.getMessage());
        }
    }

    @Override
    public void onListenerDisconnected() {
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(sessionsListener); } catch (Exception ignored) {}
        for (Map.Entry<MediaSession.Token, MediaController> en : controllers.entrySet()) {
            MediaController.Callback cb = callbacks.get(en.getKey());
            if (cb != null) try { en.getValue().unregisterCallback(cb); } catch (Exception ignored) {}
        }
        controllers.clear();
        callbacks.clear();
        Store.log(this, "⛔ 알림 접근 꺼짐");
        super.onListenerDisconnected();
    }

    private void attach(List<MediaController> list) {
        if (list == null) return;
        for (final MediaController c : list) {
            final MediaSession.Token token = c.getSessionToken();
            if (controllers.containsKey(token)) continue;
            MediaController.Callback cb = new MediaController.Callback() {
                @Override public void onMetadataChanged(MediaMetadata m) { report(c, m); }
                @Override public void onPlaybackStateChanged(PlaybackState s) { report(c, c.getMetadata()); }
                @Override public void onSessionDestroyed() {
                    controllers.remove(token);
                    callbacks.remove(token);
                }
            };
            c.registerCallback(cb, main);
            controllers.put(token, c);
            callbacks.put(token, cb);
            report(c, c.getMetadata());
        }
    }

    private void report(MediaController c, MediaMetadata m) {
        if (m == null) return;
        String title = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (title == null || title.isEmpty()) title = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if (title == null || title.isEmpty()) return;
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        PlaybackState ps = c.getPlaybackState();
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        String app = Store.label(this, c.getPackageName());
        String line = title + (artist != null && !artist.isEmpty() ? " / " + artist : "") + "  (" + app + ")";
        if (playing) {
            Store.setNow(this, "▶ " + line);
            if (!line.equals(last)) {
                last = line;
                Store.log(this, "▶ 재생: " + line);
            }
        } else if (("▶ " + line).equals(Store.now(this))) {
            Store.setNow(this, "⏸ " + line);
        }
    }
}
