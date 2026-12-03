package kr.gangbuk.tabletcheck;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 태블릿 안에서만 도는 'DNS 필터' VPN.
 * 인터넷 데이터는 VPN을 거치지 않고, 주소 찾기(DNS) 요청만 이 앱이 받아서
 * AI 사이트 주소면 '없는 주소'로 답하고 나머지는 원래 DNS 서버로 그대로 넘긴다.
 * 어떤 데이터도 밖(선생님/서버)으로 보내지 않는다.
 */
public class DnsVpnService extends VpnService implements Runnable {

    static volatile boolean running;
    /** 선생님이 AI 차단을 켠 수업 중일 때만 true (GuardService가 설정) */
    static volatile boolean blockAiNow;
    static final String ACTION_STOP = "kr.gangbuk.tabletcheck.STOP_VPN";

    private static final String VPN_ADDR = "10.111.222.2";
    private static final String DNS_ADDR = "10.111.222.1";

    // AI 사이트 (이 주소와 그 하위 주소를 모두 막음)
    static final String[] AI_DOMAINS = {
            "chatgpt.com", "openai.com", "oaiusercontent.com",
            "gemini.google.com", "bard.google.com", "aistudio.google.com", "notebooklm.google.com",
            "grok.com", "x.ai",
            "claude.ai",
            "perplexity.ai",
            "copilot.microsoft.com", "copilot.cloud.microsoft",
            "deepseek.com",
            "wrtn.ai", "wrtn.io",
            "qanda.ai", "gauthmath.com", "gauth.com",
            "character.ai", "poe.com", "chat.mistral.ai", "you.com"
    };

    private ParcelFileDescriptor tun;
    private FileOutputStream out;
    private ExecutorService pool;
    private Thread thread;
    private volatile boolean stopping;
    private InetAddress upstream;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Long> lastNotice = new HashMap<>();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdown(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_STICKY;
        stopping = false;
        try {
            upstream = findUpstream();
            Builder b = new Builder()
                    .setSession("수업 관리")
                    .addAddress(VPN_ADDR, 32)
                    .addDnsServer(DNS_ADDR)
                    .addRoute(DNS_ADDR, 32)   // DNS 요청만 VPN으로, 나머지 인터넷은 그대로
                    .setBlocking(true)
                    .setConfigureIntent(PendingIntent.getActivity(this, 0,
                            new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
            try { b.addDisallowedApplication(getPackageName()); } catch (Exception ignored) {}
            tun = b.establish();
            if (tun == null) {
                Store.log(this, "❌ AI 사이트 차단(VPN) 시작 실패: 연결 허용이 필요해요");
                stopSelf();
                return START_NOT_STICKY;
            }
            out = new FileOutputStream(tun.getFileDescriptor());
            pool = Executors.newFixedThreadPool(4);
            running = true;
            thread = new Thread(this, "dns-filter");
            thread.start();
            Store.log(this, "✅ AI 사이트 차단(VPN) 연결됨 · DNS " + upstream.getHostAddress());
            String pdns = Settings.Global.getString(getContentResolver(), "private_dns_mode");
            if ("hostname".equals(pdns)) {
                Store.log(this, "⚠️ '개인 DNS'가 직접 지정돼 있어 사이트 차단이 안 될 수 있어요");
            }
        } catch (Exception e) {
            Store.log(this, "❌ AI 사이트 차단(VPN) 시작 실패: " + e.getMessage());
            shutdown(false);
            stopSelf();
        }
        return START_STICKY;
    }

    /** VPN이 아닌 실제 네트워크(학교 와이파이)의 DNS 서버를 찾는다. */
    private InetAddress findUpstream() throws Exception {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (InetAddress a : lp.getDnsServers()) {
                    if (a instanceof Inet4Address && !a.getHostAddress().equals(DNS_ADDR)) return a;
                }
            }
        }
        return InetAddress.getByName("8.8.8.8");
    }

    @Override
    public void run() {
        byte[] buf = new byte[32767];
        try (FileInputStream in = new FileInputStream(tun.getFileDescriptor())) {
            while (!stopping) {
                int n = in.read(buf);
                if (n <= 0) { Thread.sleep(20); continue; }
                handle(Arrays.copyOf(buf, n));
            }
        } catch (Exception e) {
            if (!stopping) Store.log(this, "⚠️ AI 사이트 차단(VPN) 오류: " + e.getMessage());
        }
    }

    private void handle(final byte[] p) {
        if (p.length < 28 || ((p[0] >> 4) & 0xF) != 4) return;   // IPv4만
        int ihl = (p[0] & 0xF) * 4;
        if ((p[9] & 0xFF) != 17) return;                          // UDP만
        int total = u16(p, 2);
        if (total > p.length || ihl + 8 > total) return;
        final int sport = u16(p, ihl);
        int dport = u16(p, ihl + 2);
        if (dport != 53) return;
        int dnsOff = ihl + 8;
        int dnsLen = Math.min(u16(p, ihl + 4) - 8, total - dnsOff);
        if (dnsLen < 12) return;
        final byte[] q = Arrays.copyOfRange(p, dnsOff, dnsOff + dnsLen);
        final byte[] src = Arrays.copyOfRange(p, 12, 16);
        final byte[] dst = Arrays.copyOfRange(p, 16, 20);

        String name = qname(q);
        if (name != null && blockAiNow && isAiDomain(name)) {
            write(dst, src, 53, sport, nxdomain(q));
            notice(name);
            return;
        }
        if (pool == null) return;
        pool.execute(new Runnable() {
            @Override public void run() {
                byte[] r = forward(q);
                if (r != null) write(dst, src, 53, sport, r);
            }
        });
    }

    static boolean isAiDomain(String name) {
        for (String d : AI_DOMAINS) if (name.equals(d) || name.endsWith("." + d)) return true;
        return false;
    }

    private byte[] forward(byte[] q) {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            protect(s);   // 이 소켓은 VPN을 거치지 않게
            s.setSoTimeout(4000);
            s.send(new DatagramPacket(q, q.length, upstream, 53));
            byte[] rb = new byte[4096];
            DatagramPacket rp = new DatagramPacket(rb, rb.length);
            s.receive(rp);
            return Arrays.copyOf(rb, rp.getLength());
        } catch (Exception e) {
            return null;
        } finally {
            if (s != null) s.close();
        }
    }

    private static String qname(byte[] q) {
        StringBuilder sb = new StringBuilder();
        int i = 12;
        while (i < q.length) {
            int len = q[i] & 0xFF;
            if (len == 0) break;
            if ((len & 0xC0) != 0) return null;
            i++;
            if (i + len > q.length) return null;
            if (sb.length() > 0) sb.append('.');
            sb.append(new String(q, i, len, StandardCharsets.US_ASCII));
            i += len;
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /** '그런 주소 없음(NXDOMAIN)' 응답을 만든다. */
    private static byte[] nxdomain(byte[] q) {
        int i = 12;
        while (i < q.length && (q[i] & 0xFF) != 0) i += (q[i] & 0xFF) + 1;
        int qend = Math.min(i + 1 + 4, q.length);
        byte[] r = Arrays.copyOf(q, qend);
        r[2] = (byte) (0x80 | (q[2] & 0x79));   // 응답 표시, opcode·RD 유지
        r[3] = (byte) 0x83;                     // RA=1, RCODE=3(NXDOMAIN)
        for (int k = 6; k < 12; k++) r[k] = 0;  // answer/authority/additional = 0
        return r;
    }

    private void write(byte[] srcIp, byte[] dstIp, int sport, int dport, byte[] payload) {
        int ulen = 8 + payload.length;
        int tot = 20 + ulen;
        byte[] pk = new byte[tot];
        pk[0] = 0x45;
        put16(pk, 2, tot);
        pk[6] = 0x40;          // Don't Fragment
        pk[8] = 64;            // TTL
        pk[9] = 17;            // UDP
        System.arraycopy(srcIp, 0, pk, 12, 4);
        System.arraycopy(dstIp, 0, pk, 16, 4);
        put16(pk, 10, checksum(pk, 0, 20));
        put16(pk, 20, sport);
        put16(pk, 22, dport);
        put16(pk, 24, ulen);
        put16(pk, 26, 0);      // IPv4 UDP 체크섬 생략 허용
        System.arraycopy(payload, 0, pk, 28, payload.length);
        try {
            synchronized (this) { if (out != null) out.write(pk); }
        } catch (Exception ignored) {}
    }

    private void notice(final String name) {
        long now = System.currentTimeMillis();
        synchronized (lastNotice) {
            Long last = lastNotice.get(name);
            if (last != null && now - last < 10_000) return;
            lastNotice.put(name, now);
        }
        GuardService g = GuardService.instance;
        if (g != null) g.event("🤖 AI 사이트 차단: " + name);
        else Store.log(this, "🤖 AI 사이트 차단: " + name);
        main.post(new Runnable() {
            @Override public void run() {
                if (Settings.canDrawOverlays(DnsVpnService.this) && !Overlay.MAIN.key().startsWith("lock:")) {
                    Overlay.MAIN.show(DnsVpnService.this, "block", "🤖",
                            "AI 사이트는 선생님이 허용할 때만 쓸 수 있어요", name, 3);
                }
            }
        });
    }

    private static int u16(byte[] b, int o) { return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF); }

    private static void put16(byte[] b, int o, int v) { b[o] = (byte) (v >> 8); b[o + 1] = (byte) v; }

    private static int checksum(byte[] b, int off, int len) {
        long sum = 0;
        for (int i = off; i < off + len; i += 2) sum += ((b[i] & 0xFF) << 8) | (i + 1 < off + len ? (b[i + 1] & 0xFF) : 0);
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (int) (~sum & 0xFFFF);
    }

    private void shutdown(boolean byUser) {
        boolean was = running;
        stopping = true;
        running = false;
        if (pool != null) { pool.shutdownNow(); pool = null; }
        synchronized (this) {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            out = null;
        }
        try { if (tun != null) tun.close(); } catch (Exception ignored) {}
        tun = null;
        if (was) Store.log(this, byUser ? "⏹ AI 사이트 차단(VPN) 끔" : "⛔ AI 사이트 차단(VPN) 끊김");
    }

    @Override
    public void onRevoke() {
        GuardService g = GuardService.instance;
        if (g != null) g.event("⚠️ AI 사이트 차단(VPN)이 꺼짐");
        else Store.log(this, "⚠️ AI 사이트 차단(VPN)이 꺼짐");
        shutdown(false);
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        shutdown(false);
        super.onDestroy();
    }
}
