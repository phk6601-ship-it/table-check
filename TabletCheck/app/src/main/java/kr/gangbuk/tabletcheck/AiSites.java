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

    static String match(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("\\s+", "").replace(',', '.');
        // 글자 인식이 자주 헷갈리는 모양 보정: rn→m, 0→o, 1/|→l
        String t = s.replace("rn", "m").replace('0', 'o').replace('|', 'l');
        for (String d : SITES) {
            if (s.contains(d) || t.contains(d)) return d;
        }
        return null;
    }
}
