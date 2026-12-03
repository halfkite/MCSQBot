package cn.mcsqbot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/** Separate, persistent keyword rules and QQ group editing policy. */
final class KeywordStore {
    static final class Data {
        boolean allowGroupAdd = false;
        boolean adminOnly = true;
        List<Config.KeywordRule> rules = new ArrayList<>();
    }

    private final Path file;
    volatile Data data;

    KeywordStore(Path file, List<Config.KeywordRule> legacy) throws IOException {
        this.file = file;
        if (Files.exists(file)) {
            data = parse(Files.readString(file));
            importLegacyIfEmpty(legacy);
        } else {
            Data initial = new Data();
            if (legacy != null) initial.rules.addAll(legacy);
            validate(initial);
            write(initial);
            data = initial;
        }
    }

    synchronized void reload() throws IOException { data = parse(Files.readString(file)); }

    synchronized void replace(Data next) throws IOException {
        validate(next);
        write(next);
        data = next;
    }

    synchronized void importLegacyIfEmpty(List<Config.KeywordRule> legacy) throws IOException {
        if (legacy == null || legacy.isEmpty()) return;
        if (!data.rules.isEmpty()) {
            McsqBotMod.LOGGER.warn("keywords.yml already has rules; old config.yml keyword rules were not imported");
            return;
        }
        Data next = copy(data);
        next.rules.addAll(legacy);
        validate(next);
        write(next);
        data = next;
    }

    synchronized void add(String keyword, String reply, String match) throws IOException {
        Data next = copy(data);
        next.rules.removeIf(rule -> rule.keyword.equals(keyword) && rule.match.equals(match));
        Config.KeywordRule rule = new Config.KeywordRule();
        rule.keyword = keyword; rule.reply = reply; rule.match = match;
        next.rules.add(rule);
        validate(next);
        write(next);
        data = next;
    }

    synchronized boolean remove(String keyword) throws IOException {
        Data next = copy(data);
        if (!next.rules.removeIf(rule -> rule.keyword.equals(keyword))) return false;
        write(next);
        data = next;
        return true;
    }

    static Data parse(String source) throws IOException {
        try {
            Object rootValue = new Load(LoadSettings.builder().setAllowDuplicateKeys(false).build()).loadFromString(source);
            if (!(rootValue instanceof Map<?, ?> root)) throw new IOException("keywords.yml root must be a mapping");
            Data result = new Data();
            if (root.containsKey("allowGroupAdd")) result.allowGroupAdd = booleanValue(root.get("allowGroupAdd"), "allowGroupAdd");
            if (root.containsKey("adminOnly")) result.adminOnly = booleanValue(root.get("adminOnly"), "adminOnly");
            Object rulesValue = root.get("rules");
            if (!(rulesValue instanceof List<?> rules)) throw new IOException("keywords.yml rules must be a list");
            for (Object value : rules) {
                if (!(value instanceof Map<?, ?> row)) throw new IOException("Invalid keyword rule");
                Config.KeywordRule rule = new Config.KeywordRule();
                rule.keyword = string(row.get("keyword"));
                rule.reply = string(row.get("reply"));
                rule.match = row.containsKey("match") ? string(row.get("match")) : "contains";
                result.rules.add(rule);
            }
            validate(result);
            return result;
        } catch (IOException e) { throw e; }
        catch (RuntimeException e) { throw new IOException("Invalid keywords.yml: " + e.getMessage(), e); }
    }

    static void validate(Data data) throws IOException {
        if (data == null || data.rules == null) throw new IOException("keywords.yml rules must be a list");
        if (data.rules.size() > 200) throw new IOException("keywords.yml supports at most 200 rules");
        for (Config.KeywordRule rule : data.rules) {
            if (rule == null || rule.keyword == null || rule.keyword.isBlank() || rule.keyword.length() > 80
                    || rule.reply == null || rule.reply.isBlank() || rule.reply.length() > 400
                    || rule.match == null || !rule.match.matches("contains|exact|regex"))
                throw new IOException("Keyword rules need keyword (1-80), reply (1-400), and match (contains/exact/regex)");
            if ("regex".equals(rule.match)) try { Pattern.compile(rule.keyword); }
            catch (RuntimeException e) { throw new IOException("Invalid keyword regex: " + rule.keyword, e); }
        }
    }

    static String render(Data data) {
        StringBuilder out = new StringBuilder("# MCSQBot QQ 群和游戏聊天关键词自动回复；主开关在 config.yml 的 keywords.enabled\n");
        List<ConfigFile.CommentedLine> lines = new ArrayList<>();
        lines.add(new ConfigFile.CommentedLine("allowGroupAdd: " + data.allowGroupAdd, "是否允许通过 QQ 群指令添加和删除关键词，默认关闭"));
        lines.add(new ConfigFile.CommentedLine("adminOnly: " + data.adminOnly, "群内修改是否仅限群管理员或已绑定管理账号，默认开启"));
        if (data.rules.isEmpty()) {
            lines.add(new ConfigFile.CommentedLine("rules: []", "关键词规则；按顺序匹配，只回复第一条命中的规则"));
        } else {
            lines.add(new ConfigFile.CommentedLine("rules:", "关键词规则；按顺序匹配，只回复第一条命中的规则"));
            for (Config.KeywordRule rule : data.rules) {
                lines.add(new ConfigFile.CommentedLine("  - keyword: " + quote(rule.keyword), "触发词；regex 模式可写正则表达式"));
                lines.add(new ConfigFile.CommentedLine("    match: " + quote(rule.match), "contains 包含、exact 完全一致、regex 正则"));
                lines.add(new ConfigFile.CommentedLine("    reply: " + quote(rule.reply), "回复内容"));
            }
        }
        ConfigFile.appendAligned(out, lines);
        return out.toString();
    }

    private void write(Data next) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        String contents = render(next);
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                Files.writeString(temp, contents);
                try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (IOException e) {
                if (attempt == 4) throw e;
                try { Thread.sleep(50L * (attempt + 1)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while saving keywords.yml", interrupted);
                }
            }
        }
    }

    private static Data copy(Data source) {
        Data next = new Data();
        next.allowGroupAdd = source.allowGroupAdd;
        next.adminOnly = source.adminOnly;
        next.rules.addAll(source.rules);
        return next;
    }

    private static boolean booleanValue(Object value, String name) throws IOException {
        if (!(value instanceof Boolean parsed)) throw new IOException("keywords.yml " + name + " must be true or false");
        return parsed;
    }
    private static String string(Object value) { return value == null ? "" : value.toString(); }
    private static String quote(String value) { return Store.JSON.toJson(value); }
}
