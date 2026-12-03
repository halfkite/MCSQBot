package cn.mcsqbot;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Removes the bot mention before command matching or chat relaying. */
final class QqMessageText {
    private static final Pattern LEADING_MENTION = Pattern.compile(
            "^(?:\\[CQ:at,[^\\]]+\\]|<@!?[^>\\s]+>|@[^\\s\\u00a0]+)[\\s\\u00a0]*");
    private static final Pattern FACE_TAG = Pattern.compile(
            "\\[CQ:(?:face|mface|emoji)(?:,[^\\]]*)?\\]|<(?:emoji|face):[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern QQ_FACE_TAG = Pattern.compile(
            "<(?=[^<>]*\\bfaceType\\s*=)(?=[^<>]*\\bfaceId\\s*=)(?=[^<>]*\\bext\\s*=)[^<>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_TAG = Pattern.compile(
            "<(?=[^<>]*\\b(?:imageType|imageId|imageUrl|imgType)\\s*=)[^<>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_TAG = Pattern.compile(
            "<(?=[^<>]*\\b(?:fileName|file_name|fileType|fileId)\\s*=)[^<>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CQ_SEGMENT = Pattern.compile("\\[CQ:([A-Za-z0-9_-]+)(?:,([^\\]]*))?\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern CQ_ATTRIBUTE = Pattern.compile("(?:^|,)\\s*(?:name|filename|fileName|file_name|file)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,]*))", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_BRACKET = Pattern.compile("&#(91|93|x0*5b|x0*5d);", Pattern.CASE_INSENSITIVE);
    private static final Pattern MOJIBAKE_EMOJI = Pattern.compile(
            "\\u00f0\\u0178[\\p{L}\\p{M}\\p{N}\\p{P}\\p{S}]{0,4}"
                    + "|\\u00f0[\\p{Cc}]{2,4}|\\u00ef\\u00b8\\p{Cc}|\\u00e2\\p{Cc}{1,2}");
    private static final Pattern KEYCAP = Pattern.compile("[0-9#*]\\uFE0F?\\u20E3");

    private QqMessageText() { }

    static String normalize(String message, boolean mentioned) {
        String text = decodeBrackets(message == null ? "" : message.strip());
        if (!mentioned) return readable(text);
        Matcher matcher;
        while ((matcher = LEADING_MENTION.matcher(text)).find()) text = text.substring(matcher.end()).strip();
        return readable(text);
    }

    static String commandText(String message, boolean mentioned) {
        String text = message == null ? "" : message.strip();
        if (!mentioned) return text;
        Matcher matcher;
        while ((matcher = LEADING_MENTION.matcher(text)).find()) text = text.substring(matcher.end()).strip();
        return text;
    }

    static String readable(String message) {
        String decoded = decodeBrackets(message);
        decoded = MOJIBAKE_EMOJI.matcher(decoded).replaceAll("[表情]");
        decoded = QQ_FACE_TAG.matcher(decoded).replaceAll("[表情]");
        decoded = IMAGE_TAG.matcher(decoded).replaceAll("[图片]");
        decoded = replaceFileTags(decoded);
        String source = replaceSegments(decoded);
        source = KEYCAP.matcher(FACE_TAG.matcher(source).replaceAll("[表情]"))
                .replaceAll("[表情]");
        StringBuilder result = new StringBuilder(source.length());
        boolean previousEmoji = false;
        for (int offset = 0; offset < source.length();) {
            int codePoint = source.codePointAt(offset);
            boolean emoji = isEmoji(codePoint)
                    || codePoint == 0xFFFD || codePoint == 0xFFFC
                    || Character.isSurrogate(source.charAt(offset)) && Character.charCount(codePoint) == 1
                    || Character.getType(codePoint) == Character.PRIVATE_USE;
            if (emoji) {
                if (!previousEmoji) result.append("[表情]");
            } else result.appendCodePoint(codePoint);
            previousEmoji = emoji;
            offset += Character.charCount(codePoint);
        }
        return Bridge.clean(result.toString(), 400);
    }

    private static String decodeBrackets(String message) {
        return HTML_BRACKET.matcher(message).replaceAll(match -> {
            String bracket = match.group(1).toLowerCase(java.util.Locale.ROOT);
            return "91".equals(bracket) || bracket.endsWith("5b") ? "[" : "]";
        });
    }

    private static String replaceSegments(String text) {
        Matcher matcher = CQ_SEGMENT.matcher(text);
        StringBuilder result = new StringBuilder(text.length());
        while (matcher.find()) {
            String kind = matcher.group(1).toLowerCase(java.util.Locale.ROOT);
            String details = matcher.group(2) == null ? "" : matcher.group(2);
            String replacement = switch (kind) {
                case "face", "mface", "emoji" -> "[表情]";
                case "image" -> "[图片]";
                case "record", "audio" -> "[语音]";
                case "video" -> "[视频]";
                case "file" -> filePlaceholder(segmentFileName(details));
                case "json", "xml" -> "[卡片消息]";
                case "at" -> "[提及]";
                case "reply" -> "";
                default -> "[消息]";
            };
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    static String filePlaceholder(String filename) {
        String name = filename == null ? "" : filename.strip().replace('\\', '/');
        int query = name.indexOf('?');
        if (query >= 0) name = name.substring(0, query);
        int fragment = name.indexOf('#');
        if (fragment >= 0) name = name.substring(0, fragment);
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        try { name = java.net.URLDecoder.decode(name, java.nio.charset.StandardCharsets.UTF_8); }
        catch (IllegalArgumentException ignored) { }
        return name.toLowerCase(java.util.Locale.ROOT).endsWith(".litematic") ? "[投影文件]" : "[文件]";
    }

    static String attachmentPlaceholder(String filename, String contentType) {
        if ("[投影文件]".equals(filePlaceholder(filename)))
            return "[投影文件]";
        if (contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).startsWith("image/"))
            return "[图片]";
        String name = filename == null ? "" : filename.toLowerCase(java.util.Locale.ROOT);
        if (name.matches(".*\\.(png|jpe?g|gif|webp|bmp)(?:[?#].*)?$")) return "[图片]";
        return "[文件]";
    }

    private static String segmentFileName(String details) {
        Matcher matcher = CQ_ATTRIBUTE.matcher(details);
        if (!matcher.find()) return "";
        for (int i = 1; i <= matcher.groupCount(); i++) if (matcher.group(i) != null) return matcher.group(i);
        return "";
    }

    private static String replaceFileTags(String text) {
        Matcher matcher = FILE_TAG.matcher(text);
        StringBuilder result = new StringBuilder(text.length());
        while (matcher.find()) {
            String tag = matcher.group();
            String attributes = tag.substring(1, tag.length() - 1);
            matcher.appendReplacement(result, Matcher.quoteReplacement(filePlaceholder(segmentFileName(attributes))));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static boolean isEmoji(int codePoint) {
        return codePoint >= 0x1F000 && codePoint <= 0x1FAFF
                || codePoint >= 0x2600 && codePoint <= 0x27BF
                || codePoint >= 0xFE0E && codePoint <= 0xFE0F
                || codePoint == 0x200D || codePoint == 0x20E3;
    }
}
