package kr.gangbuk.tabletcheck;

import java.util.Locale;

/** AI 사이트 주소 목록과, 글자 인식 결과에서 찾는 방법. */
final class AiSites {
    private AiSites() {}

    // 주소창에 보이는 형태 (점 포함이라 일반 글 속 'ChatGPT' 같은 단어로는 걸리지 않음)
    static final String[] SITES = {
            "chatgpt.com", "chat.openai.com",
            "gemini.google.com", "aistudio.google.com", "notebooklm.google.com",
            "grok.com",
            "claude.ai",
            "perplexity.ai",
            "copilot.microsoft.com",
            "deepseek.com",
            "wrtn.ai", "wrtn.io",
            "qanda.ai", "gauthmath.com",
            "character.ai", "poe.com", "chat.mistral.ai"
    };

    // 웹 게임 사이트
    static final String[] GAME_SITES = {
            "poki.com", "crazygames.com", "y8.com", "friv.com", "miniclip.com", "kizi.com",
            "coolmathgames.com", "roblox.com", "now.gg", "gamepix.com", "agame.com", "armorgames.com",
            "1001games.com", "gameflare.com", "silvergames.com", "io-games.zone", "slither.io",
            "krunker.io", "shellshock.io", "zombsroyale.io", "skribbl.io"
    };

    static String match(String raw) { return matchIn(SITES, raw); }

    static String matchGame(String raw) { return matchIn(GAME_SITES, raw); }

    /** 브라우저 주소창의 유튜브 주소 (youtube.com, m.youtube.com, youtu.be) */
    static final String[] YT_SITES = { "youtube.com", "youtu.be" };

    static String matchYoutube(String raw) { return matchIn(YT_SITES, raw); }

    private static String matchIn(String[] list, String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("\\s+", "").replace(',', '.');
        // 글자 인식이 자주 헷갈리는 모양 보정: rn→m, 0→o, 1/|→l
        String t = s.replace("rn", "m").replace('0', 'o').replace('|', 'l');
        for (String d : list) {
            if (s.contains(d) || t.contains(d)) return d;
        }
        return null;
    }
}
