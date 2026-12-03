package cn.mcsqbot;

import java.util.regex.Pattern;

/** The first matching QQ group keyword produces one configured reply. */
final class KeywordReplies {
    private KeywordReplies() { }

    static String reply(java.util.List<Config.KeywordRule> rules, String message) {
        if (rules == null) return null;
        for (Config.KeywordRule rule : rules) {
            if (rule == null || rule.keyword == null || rule.keyword.isBlank() || rule.reply == null) continue;
            boolean matched = switch (rule.match) {
                case "exact" -> message.equals(rule.keyword);
                case "regex" -> Pattern.compile(rule.keyword).matcher(message).find();
                default -> message.contains(rule.keyword);
            };
            if (matched) return rule.reply;
        }
        return null;
    }
}
