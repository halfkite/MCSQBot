package cn.mcsqbot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

final class Store {
    static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final List<String> MIGRATABLE_FILES = List.of(
            "config.yml", "config.json5", "config.json",
            "keywords.yml", "command-presets.yml",
            "whitelist.yml", "bindings.json", "online-times.json");
    private final Path dir;
    volatile Config config;
    final KeywordStore keywords;
    final CommandPresetStore commandPresets;
    final Map<String, Binding> bindings = new ConcurrentHashMap<>();

    record Binding(String provider, String qqId, String uuid, String gameName, String qqNumber) {
        Binding { qqNumber = qqNumber == null ? "" : qqNumber; }
        Binding(String provider, String qqId, String uuid, String gameName) {
            this(provider, qqId, uuid, gameName, "");
        }
    }

    static void migrateLegacyDirectoryIfNeeded(Path legacyDir, Path targetDir) throws IOException {
        if (Files.exists(targetDir) || !Files.isDirectory(legacyDir)) return;
        Files.createDirectories(targetDir);
        for (String name : MIGRATABLE_FILES) {
            Path src = legacyDir.resolve(name);
            if (Files.isRegularFile(src)) {
                Files.copy(src, targetDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        McsqBotMod.LOGGER.info("MCSQBot 已从旧配置目录 {} 迁移配置到 {}（原目录已保留作备份）", legacyDir, targetDir);
    }

    Store(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir);
        Path configFile = dir.resolve("config.yml");
        Path oldJson5File = dir.resolve("config.json5");
        Path oldFile = dir.resolve("config.json");
        boolean migrateJson5 = !Files.exists(configFile) && Files.exists(oldJson5File);
        boolean migrateOldFile = !Files.exists(configFile) && !migrateJson5 && Files.exists(oldFile);
        if (Files.exists(configFile)) {
            config = ConfigFile.parse(Files.readString(configFile));
        } else if (migrateJson5) {
            config = ConfigFile.parseLegacyJson5(Files.readString(oldJson5File));
        } else if (migrateOldFile) {
            config = ConfigFile.parseLegacyJson(Files.readString(oldFile));
        } else {
            config = Config.withExamples();
            config.server.web.adminToken = token();
            config.server.cluster.secret = token();
            saveConfig();
        }
        if (config == null || config.server == null || config.server.web == null
                || config.server.web.adminToken == null || config.server.web.adminToken.isBlank())
            throw new IOException("Invalid config.yml or empty server.web.adminToken");
        config.normalizeDefaults();
        validateConfig(config);
        keywords = new KeywordStore(dir.resolve("keywords.yml"), config.keywords.rules);
        commandPresets = new CommandPresetStore(dir.resolve("command-presets.yml"));
        config.keywords.rules.clear();
        if (Files.exists(configFile) && !migrateJson5 && !migrateOldFile)
            upgradeConfigIfNeeded(configFile, Files.readString(configFile), config);
        if (migrateOldFile) {
            if (config.bot == null) config.bot = Config.withExamples().bot;
            saveConfig();
        }
        if (migrateJson5) saveConfig();
        Path whitelistFile = dir.resolve("whitelist.yml");
        Path oldBindings = dir.resolve("bindings.json");
        if (Files.exists(whitelistFile)) {
            if (readWhitelist(Files.readString(whitelistFile))) {
                Path backup = whitelistFile.resolveSibling("whitelist.yml.before-update-" + System.currentTimeMillis() + ".bak");
                Files.copy(whitelistFile, backup);
                saveBindings();
            }
        } else {
            if (Files.exists(oldBindings)) {
                Binding[] saved = JSON.fromJson(Files.readString(oldBindings), Binding[].class);
                if (saved != null) for (Binding old : saved) {
                    Binding binding = new Binding(old.provider(), old.qqId(), old.uuid(), old.gameName(),
                            inferredQqNumber(old.qqId(), old.qqNumber()));
                    bindings.put(bindingKey(binding), binding);
                }
                McsqBotMod.LOGGER.info("MCSQBot 已从 bindings.json 迁移玩家绑定；旧文件保留作备份");
            }
            saveBindings();
        }
    }

    synchronized Config readConfig() throws IOException {
        Path configFile = dir.resolve("config.yml");
        String source = Files.readString(configFile);
        Config next = ConfigFile.parse(source);
        validateConfig(next);
        keywords.reload();
        commandPresets.reload();
        keywords.importLegacyIfEmpty(next.keywords.rules);
        next.keywords.rules.clear();
        upgradeConfigIfNeeded(configFile, source, next);
        return next;
    }

    private static void upgradeConfigIfNeeded(Path file, String source, Config parsed) throws IOException {
        List<String> missing = ConfigFile.missingOptions(source, parsed);
        if (missing.isEmpty()) return;
        Path backup = file.resolveSibling(file.getFileName() + ".before-update-" + System.currentTimeMillis() + ".bak");
        Files.copy(file, backup);
        write(file, ConfigFile.render(parsed));
        McsqBotMod.LOGGER.info("MCSQBot 已补齐配置项 {}；原文件备份于 {}", missing, backup);
    }

    static void validateConfig(Config config) throws IOException {
        if (config == null) throw new IOException("Invalid config.yml");
        config.normalizeDefaults();
        if (config.server.web.adminToken.isBlank())
            throw new IOException("Invalid config.yml or empty server.web.adminToken");
        if (!config.server.id.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IOException("server.id must contain 1-64 letters, digits, '_' or '-'");
        if (config.server.name.isBlank()) throw new IOException("server.name cannot be empty");
        if (config.server.web.host.isBlank() || config.server.web.port < 1 || config.server.web.port > 65535)
            throw new IOException("server.web.host/port is invalid");
        if (!Config.validCommands(config.commands)) throw new IOException("commands configuration is invalid");
        if (config.whitelist.maxBindingsPerQq < 1 || config.whitelist.maxBindingsPerQq > 100)
            throw new IOException("whitelist.maxBindingsPerQq must be between 1 and 100");
        if (config.relay.players.joinCooldownSeconds < 0 || config.relay.players.joinCooldownSeconds > 86400
                || config.relay.players.leaveDelaySeconds < 0 || config.relay.players.leaveDelaySeconds > 3600)
            throw new IOException("relay.players join cooldown or leave delay is out of range");
        if (!config.relay.players.fakeDetection.matches("auto|prefix|unbound"))
            throw new IOException("relay.players.fakeDetection must be auto, prefix or unbound");
        try {
            for (String expression : config.relay.filters.ignorePatterns) Pattern.compile(expression);
            for (String expression : config.relay.filters.deathIgnorePatterns) Pattern.compile(expression);
        } catch (RuntimeException e) {
            throw new IOException("relay.filters contain an invalid regular expression", e);
        }
        for (Config.KeywordRule rule : config.keywords.rules) {
            if (rule == null || rule.keyword == null || rule.keyword.isBlank() || rule.reply == null
                    || rule.reply.isBlank() || rule.match == null || !rule.match.matches("contains|exact|regex"))
                throw new IOException("keywords.rules entries need keyword, reply and match (contains/exact/regex)");
            if ("regex".equals(rule.match)) try { Pattern.compile(rule.keyword); }
            catch (RuntimeException e) { throw new IOException("keywords.rules contains an invalid regular expression", e); }
        }
        if (config.bot != null) {
            Config.Bot bot = config.bot;
            if (!bot.id.matches("[A-Za-z0-9_-]{1,40}"))
                throw new IOException("bot.id must contain 1-40 letters, digits, '_' or '-'");
            if (!bot.mode.matches("official|onebot"))
                throw new IOException("bot.mode must be official or onebot");
            for (Config.Group group : bot.groups) {
                if (group == null || group.id == null || group.id.isBlank())
                    throw new IOException("bot.groups cannot contain empty IDs");
            }
            try {
                Config.durationMillis(bot.connectDelay);
                if (Config.durationMillis(bot.official.reconnectInterval) < 1)
                    throw new IllegalArgumentException("reconnect interval must be positive");
                long healthMs = Config.durationMillis(bot.onebot.healthCheckInterval);
                if (healthMs < 1_000 || healthMs > 3_600_000)
                    throw new IOException("bot.onebot.healthCheckInterval must be between 1s and 3600s");
            } catch (IOException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new IOException("bot connection delays must use values such as 3000ms and 5s", e);
            }
        }
    }

    static String key(String provider, String id) { return provider + ":" + id; }
    static String bindingKey(Binding binding) { return key(binding.provider(), binding.qqId()) + ":" + binding.uuid(); }

    synchronized void saveConfig() throws IOException { write(dir.resolve("config.yml"), ConfigFile.render(config)); }

    synchronized boolean addGroup(String provider, String group, String qqNumber) throws IOException {
        if (group == null || group.isBlank() || group.length() > 256 || group.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid group ID");
        if (qqNumber == null || !qqNumber.matches("[0-9]{5,20}")) throw new IllegalArgumentException("Invalid group QQ number");
        Config.Bot bot = config.bot;
        if (bot == null || !bot.enabled || !provider.equals(bot.id))
            throw new IllegalArgumentException("Bot is not enabled");
        if (bot.hasGroup(group)) return false;
        bot.groups.add(new Config.Group(group, qqNumber, ""));
        try { saveConfig(); }
        catch (IOException | RuntimeException e) {
            bot.groups.removeLast();
            throw e;
        }
        return true;
    }

    synchronized boolean addAdminId(String provider, String group, String sender, String qqNumber) throws IOException {
        if (sender == null || sender.isBlank() || sender.length() > 256
                || sender.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid QQ member ID");
        if (qqNumber == null || !qqNumber.matches("[0-9]{5,20}")) throw new IllegalArgumentException("Invalid QQ number");
        Config.Bot bot = config.bot;
        if (bot == null || !bot.enabled || !provider.equals(bot.id))
            throw new IllegalArgumentException("Bot is not enabled");
        if (!bot.hasGroup(group)) throw new IllegalArgumentException("Group is not configured");
        if (config.commands.isAdmin(sender)) return false;
        Config.Admin added = new Config.Admin(sender, qqNumber);
        config.commands.admins.add(added);
        try { saveConfig(); }
        catch (IOException | RuntimeException e) {
            config.commands.admins.remove(added);
            throw e;
        }
        return true;
    }

    synchronized void saveBindings() throws IOException {
        StringBuilder yaml = new StringBuilder("# MCSQBot 玩家白名单绑定；群和管理账号保存在 config.yml\n");
        if (bindings.isEmpty()) yaml.append("bindings: []\n");
        else {
            yaml.append("bindings:\n");
            bindings.values().stream().sorted(java.util.Comparator.comparing(Binding::provider)
                    .thenComparing(Binding::qqId).thenComparing(Binding::gameName)).forEach(binding -> {
                yaml.append("  - provider: ").append(JSON.toJson(binding.provider())).append('\n');
                yaml.append("    qqId: ").append(JSON.toJson(binding.qqId())).append('\n');
                yaml.append("    qqNumber: ").append(JSON.toJson(binding.qqNumber())).append('\n');
                yaml.append("    uuid: ").append(JSON.toJson(binding.uuid())).append('\n');
                yaml.append("    gameName: ").append(JSON.toJson(binding.gameName())).append('\n');
            });
        }
        write(dir.resolve("whitelist.yml"), yaml.toString());
    }

    private boolean readWhitelist(String source) throws IOException {
        try {
            Object loaded = new Load(LoadSettings.builder().setAllowDuplicateKeys(false).build()).loadFromString(source);
            if (!(loaded instanceof Map<?, ?> root) || !(root.get("bindings") instanceof List<?> list))
                throw new IOException("whitelist.yml requires a bindings list");
            boolean needsUpgrade = false;
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> row)) throw new IOException("Invalid whitelist binding row");
                if (!row.containsKey("qqNumber")) needsUpgrade = true;
                Binding binding = new Binding(required(row, "provider"), required(row, "qqId"),
                        required(row, "uuid"), required(row, "gameName"),
                        inferredQqNumber(row.get("qqId").toString(), row.get("qqNumber") == null
                                ? "" : row.get("qqNumber").toString()));
                java.util.UUID.fromString(binding.uuid());
                bindings.put(bindingKey(binding), binding);
            }
            return needsUpgrade;
        } catch (RuntimeException e) { throw new IOException("Invalid whitelist.yml: " + e.getMessage(), e); }
    }

    private static String inferredQqNumber(String qqId, String qqNumber) {
        if (qqNumber != null && !qqNumber.isBlank()) return qqNumber;
        return qqId != null && qqId.matches("[0-9]{5,20}") ? qqId : "";
    }

    private static String required(Map<?, ?> row, String key) throws IOException {
        Object value = row.get(key);
        if (value == null || value.toString().isBlank()) throw new IOException("Missing whitelist field: " + key);
        return value.toString();
    }

    private static void write(Path path, String value) throws IOException {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(tmp, value, StandardCharsets.UTF_8);
        try { Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING); }
    }

    private static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
