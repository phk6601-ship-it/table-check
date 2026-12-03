package kr.gangbuk.tabletcheck;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 태블릿을 켜거나 앱이 업데이트되면 관리 서비스를 자동으로 다시 시작한다. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        if (!Store.registered(c) || !Perm.coreOk(c)) return;
        try {
            c.startForegroundService(new Intent(c, GuardService.class));
        } catch (Exception e) {
            Store.log(c, "❌ 자동 시작 실패: " + e.getMessage());
        }
        if (Perm.vpnConsented(c)) {
            try { c.startService(new Intent(c, DnsVpnService.class)); } catch (Exception ignored) {}
        }
    }
}
