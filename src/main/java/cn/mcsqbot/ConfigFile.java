package cn.mcsqbot;

import de.marhali.json5.Json5;
import de.marhali.json5.config.Json5Options;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/** YAML configuration (schema v2) on disk with migration from v1 YAML, JSON5, and JSON. */
final class ConfigFile {
    private static final LoadSettings YAML_SETTINGS = LoadSettings.builder()
            .setAllowDuplicateKeys(false)
            .build();
    private static final Json5 LEGACY_JSON5 = new Json5(Json5Options.builder().parseComments().build());

    /** Compare the saved YAML with the v2 template for this config. */
    static List<String> missingOptions(String source, Config config) throws IOException {
        try {
            Object saved = new Load(YAML_SETTINGS).loadFromString(source);
            Object complete = new Load(YAML_SETTINGS).loadFromString(render(config));
            if (!(saved instanceof Map<?, ?> savedMap) || !(complete instanceof Map<?, ?> completeMap))
                throw new IOException("YAML root must be a mapping");
            List<String> missing = new ArrayList<>();
            if (!(savedMap.get("configVersion") instanceof Number version) || version.intValue() < Config.CURRENT_VERSION)
                missing.add("configVersion (v" + Config.CURRENT_VERSION + ")");
            collectMissing(completeMap, savedMap, "", missing);
            for (String legacyKey : List.of("instance", "groupCommands", "botProfiles", "botset", "serverId", "qq")) {
                if (savedMap.containsKey(legacyKey)) missing.add(legacyKey + " (旧版配置结构)");
            }
            if (savedMap.get("commands") instanceof Map<?, ?> savedCommands) {
                if (savedCommands.get("builtin") instanceof Map<?, ?> builtin) {
                    if (builtin.get("unbind") instanceof Map<?, ?> unbind && "解绑白名单".equals(unbind.get("name")))
                        missing.add("commands.builtin.unbind.name (旧名称)");
                    if (builtin.get("queryBindings") instanceof Map<?, ?> query && "我的白名单".equals(query.get("name")))
                        missing.add("commands.builtin.queryBindings.name (旧名称)");
                }
                if (savedCommands.get("unbind") instanceof Map<?, ?> unbind && "解绑白名单".equals(unbind.get("name")))
                    missing.add("commands.unbind.name (旧名称)");
                if (savedCommands.get("myBindings") instanceof Map<?, ?> query && "我的白名单".equals(query.get("name")))
                    missing.add("commands.myBindings.name (旧名称)");
            }
            if (savedMap.get("keywords") instanceof Map<?, ?> oldKeywords && oldKeywords.containsKey("rules"))
                missing.add("keywords.rules (已迁移到 keywords.yml)");
            return missing;
        } catch (RuntimeException e) {
            throw new IOException("Cannot inspect config.yml options: " + e.getMessage(), e);
        }
    }

    private static void collectMissing(Map<?, ?> complete, Map<?, ?> saved, String parent, List<String> missing) {
        for (Map.Entry<?, ?> entry : complete.entrySet()) {
            String key = entry.getKey().toString();
            String path = parent.isEmpty() ? key : parent + "." + key;
            if (!saved.containsKey(key)) {
                missing.add(path);
            } else if (entry.getValue() instanceof Map<?, ?> nested) {
                Object value = saved.get(key);
                if (value instanceof Map<?, ?> savedNested) collectMissing(nested, savedNested, path, missing);
                else missing.add(path);
            } else if (entry.getValue() instanceof List<?> completeList && saved.get(key) instanceof List<?> savedList) {
                for (int i = 0; i < Math.min(completeList.size(), savedList.size()); i++) {
                    Object expected = completeList.get(i), actual = savedList.get(i);
                    if (expected instanceof Map<?, ?> expectedMap && actual instanceof Map<?, ?> actualMap)
                        collectMissing(expectedMap, actualMap, path + "[" + i + "]", missing);
                    else if (expected instanceof Map<?, ?>) missing.add(path + "[" + i + "]");
                }
            }
        }
    }

    static Config parse(String source) throws IOException {
        try {
            Object value = new Load(YAML_SETTINGS).loadFromString(source);
            if (!(value instanceof Map<?, ?> loaded)) throw new IOException("YAML root must be a mapping");
            Map<String, Object> root = toStringMap(loaded, true);
            if (hasMultipleBots(root))
                throw new IOException("config.yml supports one bot object only; configure it under 'bot:'");
            normalizeToV2(root);
            return fromJson(Store.JSON.toJson(root), "YAML");
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("Invalid config.yml: " + e.getMessage(), e);
        }
    }

    static Config parseLegacyJson5(String source) throws IOException {
        try {
            String strictJson = LEGACY_JSON5.serialize(LEGACY_JSON5.parse(source));
            Map<?, ?> legacy = Store.JSON.fromJson(strictJson, Map.class);
            if (legacy == null) throw new IOException("Legacy config root must be an object");
            Map<String, Object> root = toStringMap(legacy, false);
            normalizeToV2(root);
            return fromJson(Store.JSON.toJson(root), "legacy JSON5");
        } catch (RuntimeException e) {
            throw new IOException("Invalid legacy config.json5: " + e.getMessage(), e);
        }
    }

    static Config parseLegacyJson(String source) throws IOException {
        try {
            Map<?, ?> legacy = Store.JSON.fromJson(source, Map.class);
            if (legacy == null) throw new IOException("Legacy config root must be an object");
            Map<String, Object> root = toStringMap(legacy, false);
            normalizeToV2(root);
            return fromJson(Store.JSON.toJson(root), "legacy JSON");
        } catch (RuntimeException e) {
            throw new IOException("Invalid legacy config.json: " + e.getMessage(), e);
        }
    }

    private static Map<String, Object> toStringMap(Map<?, ?> source, boolean strictStringKeys) throws IOException {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() instanceof String key) result.put(key, entry.getValue());
            else if (strictStringKeys) throw new IOException("YAML keys must be strings");
        }
        return result;
    }

    private static Map<String, Object> copyMap(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) result.put(entry.getKey().toString(), entry.getValue());
            }
        }
        return result;
    }

    private static void putIfAbsent(Map<String, Object> target, String key, Object value) {
        if (value != null && !target.containsKey(key)) target.put(key, value);
    }

    private static void copyMappingIfAbsent(Map<?, ?> source, Map<String, Object> target, Map<String, String> fields) {
        if (source == null) return;
        for (Map.Entry<String, String> field : fields.entrySet()) {
            if (source.containsKey(field.getKey())) putIfAbsent(target, field.getValue(), source.get(field.getKey()));
        }
    }

    private static boolean hasMultipleBots(Map<String, Object> root) {
        Object profiles = root.containsKey("botset") ? root.get("botset") : root.get("botProfiles");
        return profiles instanceof List<?> list && list.size() > 1;
    }

    private static void normalizeToV2(Map<String, Object> root) {
        normalizeServer(root);
        normalizeBot(root);
        normalizeRelay(root);
        normalizeCommands(root);
        normalizeWhitelist(root);
        root.put("configVersion", Config.CURRENT_VERSION);
    }

    private static void normalizeServer(Map<String, Object> root) {
        Map<String, Object> server = copyMap(root.get("server"));
        Map<String, Object> web = copyMap(server.get("web"));
        Map<String, Object> cluster = copyMap(server.get("cluster"));

        if (root.get("instance") instanceof Map<?, ?> instance) {
            copyMappingIfAbsent(instance, server, Map.of("serverId", "id", "serverName", "name"));
            copyMappingIfAbsent(instance, web, Map.of(
                    "listenHost", "host", "listenPort", "port", "adminToken", "adminToken"));
            copyMappingIfAbsent(instance, cluster, Map.of("peerSecret", "secret", "peers", "peers"));
        }
        copyMappingIfAbsent(root, server, Map.of("serverId", "id", "serverName", "name"));
        copyMappingIfAbsent(root, web, Map.of(
                "listenHost", "host", "listenPort", "port", "adminToken", "adminToken"));
        copyMappingIfAbsent(root, cluster, Map.of("peerSecret", "secret", "peers", "peers"));

        for (String legacy : List.of("instance", "serverId", "serverName",
                "listenHost", "listenPort", "adminToken", "peerSecret", "peers")) {
            root.remove(legacy);
        }
        if (!web.isEmpty()) server.put("web", web);
        if (!cluster.isEmpty()) server.put("cluster", cluster);
        if (!server.isEmpty()) root.put("server", server);
    }

    private static void normalizeBot(Map<String, Object> root) {
        boolean explicitNullBot = root.containsKey("bot") && root.get("bot") == null;
        Object rawBot = root.get("bot");
        if (rawBot == null) {
            Object profiles = root.containsKey("botset") ? root.get("botset") : root.get("botProfiles");
            if (profiles != null) rawBot = chooseBot(profiles);
        }
        if (rawBot == null && root.get("qq") instanceof Map<?, ?> legacyQq) {
            Object mode = legacyQq.get("mode");
            if (mode != null && !"off".equalsIgnoreCase(mode.toString())) {
                Map<String, Object> converted = copyMap(legacyQq);
                String modeStr = mode.toString();
                putIfAbsent(converted, "id", modeStr);
                putIfAbsent(converted, "name", "official".equalsIgnoreCase(modeStr) ? "官方 QQ" : "OneBot");
                converted.put("enabled", true);
                rawBot = converted;
            }
        }
        root.remove("botset");
        root.remove("botProfiles");
        root.remove("qq");

        if (!(rawBot instanceof Map<?, ?> source)) {
            if (explicitNullBot) root.put("bot", null);
            return;
        }

        Map<String, Object> bot = copyMap(source);
        Object mode = bot.get("mode");
        if (mode != null && "qq".equalsIgnoreCase(mode.toString())) bot.put("mode", "onebot");

        if (!bot.containsKey("connectDelay") && bot.containsKey("autoConnecttime")) {
            bot.put("connectDelay", bot.get("autoConnecttime"));
        }
        bot.remove("autoConnecttime");

        Map<String, Object> official = copyMap(bot.get("official"));
        copyMappingIfAbsent(bot, official, Map.of(
                "appId", "appId", "appSecret", "appSecret", "reconnectInterval", "reconnectInterval"));
        if (!official.isEmpty()) bot.put("official", official);
        bot.remove("appId");
        bot.remove("appSecret");
        bot.remove("reconnectInterval");

        Map<String, Object> onebot = copyMap(bot.get("onebot"));
        copyMappingIfAbsent(bot, onebot, Map.of(
                "oneBotApi", "apiUrl", "oneBotToken", "accessToken", "oneBotEventSecret", "eventSecret"));
        if (!onebot.containsKey("healthCheckInterval") && bot.containsKey("reconnect") && bot.get("reconnect") != null) {
            Object reconnect = bot.get("reconnect");
            onebot.put("healthCheckInterval", reconnect instanceof Number n ? n.intValue() + "s" : reconnect.toString());
        }
        if (!onebot.isEmpty()) bot.put("onebot", onebot);
        bot.remove("oneBotApi");
        bot.remove("oneBotToken");
        bot.remove("oneBotEventSecret");
        bot.remove("reconnect");

        bot.put("groups", normalizeGroups(bot));
        bot.remove("groupRemarks");
        bot.remove("groupNumbers");
        root.put("bot", bot);
    }

    private static List<Map<String, Object>> normalizeGroups(Map<String, Object> bot) {
        List<Map<String, Object>> normalized = new ArrayList<>();
        Object rawGroups = bot.get("groups");
        List<String> legacyRemarks = new ArrayList<>();
        addSplit(legacyRemarks, bot.get("groupRemarks"));
        List<String> legacyNumbers = new ArrayList<>();
        addSplit(legacyNumbers, bot.get("groupNumbers"));

        if (rawGroups instanceof List<?> list) {
            int stringIndex = 0;
            for (Object item : list) {
                if (item instanceof Map<?, ?> groupMap) {
                    String id = string(groupMap.get("id")).strip();
                    if (!id.isBlank()) {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("id", id);
                        entry.put("qqNumber", string(groupMap.get("qqNumber")).strip());
                        entry.put("name", string(groupMap.get("name")).strip());
                        normalized.add(entry);
                    }
                } else {
                    List<String> splitIds = new ArrayList<>();
                    addSplit(splitIds, item);
                    for (String id : splitIds) {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("id", id);
                        entry.put("qqNumber", stringIndex < legacyNumbers.size() ? legacyNumbers.get(stringIndex) : "");
                        entry.put("name", stringIndex < legacyRemarks.size() ? legacyRemarks.get(stringIndex) : "");
                        normalized.add(entry);
                        stringIndex++;
                    }
                }
            }
        } else {
            List<String> splitIds = new ArrayList<>();
            addSplit(splitIds, rawGroups);
            for (int i = 0; i < splitIds.size(); i++) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", splitIds.get(i));
                entry.put("qqNumber", i < legacyNumbers.size() ? legacyNumbers.get(i) : "");
                entry.put("name", i < legacyRemarks.size() ? legacyRemarks.get(i) : "");
                normalized.add(entry);
            }
        }
        return normalized;
    }

    private static Object chooseBot(Object profiles) {
        if (profiles instanceof List<?> list) {
            if (list.size() > 1) McsqBotMod.LOGGER.warn("Old config has {} bot profiles; keeping only one enabled profile", list.size());
            for (Object value : list) {
                if (value instanceof Map<?, ?> profile && Boolean.TRUE.equals(profile.get("enabled"))) return value;
            }
            return list.isEmpty() ? null : list.getFirst();
        }
        if (profiles instanceof Map<?, ?>) return profiles;
        return null;
    }

    private static void normalizeRelay(Map<String, Object> root) {
        Map<String, Object> relay = copyMap(root.get("relay"));
        Map<String, Object> chat = copyMap(relay.get("chat"));
        Map<String, Object> events = copyMap(relay.get("events"));
        Map<String, Object> players = copyMap(relay.get("players"));
        Map<String, Object> filters = copyMap(relay.get("filters"));

        copyMappingIfAbsent(relay, chat, Map.of(
                "gameChat", "gameToQq", "qqChat", "qqToGame", "requireBindingForChat", "requireBinding"));
        copyMappingIfAbsent(root, chat, Map.of(
                "relayGameChat", "gameToQq", "relayQqChat", "qqToGame", "requireBindingForChat", "requireBinding"));

        copyMappingIfAbsent(relay, events, Map.of(
                "achievements", "achievements", "deathMessages", "deaths",
                "playerJoin", "playerJoin", "playerLeave", "playerLeave",
                "fakePlayerJoin", "fakePlayerJoin", "fakePlayerLeave", "fakePlayerLeave",
                "serverStartNotice", "serverStart", "serverStopNotice", "serverStop",
                "disconnectNotice", "botDisconnect"));
        copyMappingIfAbsent(root, events, Map.of(
                "relayAdvancements", "achievements", "relayDeaths", "deaths",
                "relayPlayerJoin", "playerJoin", "relayPlayerLeave", "playerLeave",
                "relayFakePlayerJoin", "fakePlayerJoin", "relayFakePlayerLeave", "fakePlayerLeave",
                "serverStartNotice", "serverStart", "serverStopNotice", "serverStop",
                "disconnectNotice", "botDisconnect"));

        copyMappingIfAbsent(relay, players, Map.of(
                "joinMessageCooldownSeconds", "joinCooldownSeconds",
                "playerLeaveDelaySeconds", "leaveDelaySeconds",
                "fakePlayerDetection", "fakeDetection",
                "fakePlayerPrefix", "fakePrefix"));
        copyMappingIfAbsent(root, players, Map.of(
                "joinMessageCooldownSeconds", "joinCooldownSeconds",
                "playerLeaveDelaySeconds", "leaveDelaySeconds",
                "fakePlayerDetection", "fakeDetection",
                "fakePlayerPrefix", "fakePrefix"));

        copyMappingIfAbsent(relay, filters, Map.of(
                "ignorePatterns", "ignorePatterns", "deathIgnorePatterns", "deathIgnorePatterns"));
        copyMappingIfAbsent(root, filters, Map.of(
                "ignorePatterns", "ignorePatterns", "deathIgnorePatterns", "deathIgnorePatterns"));

        for (String legacyRelayKey : List.of(
                "gameChat", "qqChat", "requireBindingForChat",
                "achievements", "deathMessages", "playerJoin", "playerLeave",
                "fakePlayerJoin", "fakePlayerLeave", "serverStartNotice", "serverStopNotice", "disconnectNotice",
                "joinMessageCooldownSeconds", "playerLeaveDelaySeconds", "fakePlayerDetection", "fakePlayerPrefix",
                "ignorePatterns", "deathIgnorePatterns")) {
            relay.remove(legacyRelayKey);
        }
        for (String legacyRootKey : List.of(
                "relayGameChat", "relayQqChat", "requireBindingForChat",
                "relayAdvancements", "relayDeaths", "relayPlayerJoin", "relayPlayerLeave",
                "relayFakePlayerJoin", "relayFakePlayerLeave", "serverStartNotice", "serverStopNotice", "disconnectNotice",
                "joinMessageCooldownSeconds", "playerLeaveDelaySeconds", "fakePlayerDetection", "fakePlayerPrefix",
                "ignorePatterns", "deathIgnorePatterns")) {
            root.remove(legacyRootKey);
        }

        if (!chat.isEmpty()) relay.put("chat", chat);
        if (!events.isEmpty()) relay.put("events", events);
        if (!players.isEmpty()) relay.put("players", players);
        if (!filters.isEmpty()) relay.put("filters", filters);
        if (!relay.isEmpty()) root.put("relay", relay);
    }

    private static void normalizeCommands(Map<String, Object> root) {
        Map<String, Object> commands = copyMap(root.get("commands"));

        if (!commands.containsKey("admins") && commands.get("adminIds") instanceof List<?> list) {
            List<String> numbers = new ArrayList<>();
            addSplit(numbers, commands.get("adminQqNumbers"));
            List<Map<String, Object>> admins = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) {
                Object item = list.get(i);
                Map<String, Object> admin = new LinkedHashMap<>();
                if (item instanceof Map<?, ?> raw) {
                    admin.put("id", string(raw.get("id")));
                    admin.put("qqNumber", string(raw.get("qqNumber")));
                } else {
                    admin.put("id", string(item));
                    admin.put("qqNumber", i < numbers.size() ? numbers.get(i) : "");
                }
                admins.add(admin);
            }
            commands.put("admins", admins);
        } else if (commands.get("admins") instanceof List<?> list) {
            List<Map<String, Object>> admins = new ArrayList<>();
            for (Object item : list) {
                Map<String, Object> admin = new LinkedHashMap<>();
                if (item instanceof Map<?, ?> raw) {
                    admin.put("id", string(raw.get("id")));
                    admin.put("qqNumber", string(raw.get("qqNumber")));
                } else {
                    admin.put("id", string(item));
                    admin.put("qqNumber", "");
                }
                admins.add(admin);
            }
            commands.put("admins", admins);
        }
        commands.remove("adminIds");
        commands.remove("adminQqNumbers");

        Map<String, Object> builtin = copyMap(commands.get("builtin"));
        copyMappingIfAbsent(commands, builtin, Map.of(
                "help", "help", "list", "list", "unbind", "unbind", "myBindings", "queryBindings"));
        commands.remove("help");
        commands.remove("list");
        commands.remove("unbind");
        commands.remove("myBindings");
        if (!builtin.isEmpty()) commands.put("builtin", builtin);

        Map<String, Object> execution = copyMap(commands.get("execution"));
        if (root.get("groupCommands") instanceof Map<?, ?> groupCommands) {
            copyMappingIfAbsent(groupCommands, execution, Map.of(
                    "enabled", "presetsEnabled", "allowDirectExecution", "allowDirect"));
        }
        root.remove("groupCommands");
        if (!execution.isEmpty()) commands.put("execution", execution);

        if (!commands.isEmpty()) root.put("commands", commands);
    }

    private static void normalizeWhitelist(Map<String, Object> root) {
        Map<String, Object> whitelist = copyMap(root.get("whitelist"));
        if (whitelist.containsKey("syncVanillaWhitelist")) {
            putIfAbsent(whitelist, "syncVanilla", whitelist.get("syncVanillaWhitelist"));
            whitelist.remove("syncVanillaWhitelist");
        }
        copyMappingIfAbsent(root, whitelist, Map.of(
                "whitelistEnabled", "enabled",
                "syncVanillaWhitelist", "syncVanilla",
                "unbindOnGroupLeave", "unbindOnGroupLeave",
                "maxBindingsPerQq", "maxBindingsPerQq"));
        for (String legacy : List.of("whitelistEnabled", "syncVanillaWhitelist", "unbindOnGroupLeave", "maxBindingsPerQq")) {
            root.remove(legacy);
        }
        if (!whitelist.isEmpty()) root.put("whitelist", whitelist);
    }

    private static void addSplit(List<String> values, Object raw) {
        if (raw == null) return;
        if (raw instanceof List<?> list) {
            for (Object value : list) addSplit(values, value);
            return;
        }
        for (String value : raw.toString().split("[,\\r\\n]+")) {
            String cleaned = value.strip();
            if (!cleaned.isEmpty()) values.add(cleaned);
        }
    }

    private static Config fromJson(String json, String format) throws IOException {
        try {
            Config parsed = Store.JSON.fromJson(json, Config.class);
            if (parsed == null) throw new IOException("Empty " + format + " config");
            parsed.normalizeDefaults();
            return parsed;
        } catch (RuntimeException e) {
            throw new IOException("Invalid " + format + " config: " + e.getMessage(), e);
        }
    }

    static String render(Config c) {
        c.normalizeDefaults();
        StringBuilder out = new StringBuilder();
        out.append("# MCSQBot 配置文件（配置结构版本 v").append(Config.CURRENT_VERSION)
                .append("）；修改后游戏内执行 /mcsqbot reload 重载\n");
        out.append("configVersion: ").append(Config.CURRENT_VERSION).append("  # 配置文件结构版本，请勿手动改小\n\n");

        renderServer(out, c.server);
        out.append('\n');
        renderBot(out, c.bot);
        out.append('\n');
        renderRelay(out, c.relay);
        out.append('\n');
        renderCommands(out, c.commands);
        out.append('\n');
        renderWhitelist(out, c.whitelist);
        out.append('\n');
        renderKeywords(out, c.keywords);
        return out.toString();
    }

    private static void renderServer(StringBuilder out, Config.Server server) {
        out.append("server:  # 本服务端实例与多服互联配置\n");
        List<CommentedLine> lines = new ArrayList<>();
        lines.add(new CommentedLine("  id: " + quote(server.id), "实例唯一标识；多服互联时每个实例必须不同"));
        lines.add(new CommentedLine("  name: " + quote(server.name), "游戏消息转发到 QQ 时的前缀，也显示在管理网页"));
        lines.add(new CommentedLine("  web:", "内置管理网页与 HTTP 回调服务"));
        lines.add(new CommentedLine("    host: " + quote(server.web.host), "监听地址；仅本机访问请保持 127.0.0.1"));
        lines.add(new CommentedLine("    port: " + server.web.port, "监听端口；同机部署多个实例不能重复"));
        lines.add(new CommentedLine("    adminToken: " + quote(server.web.adminToken), "网页管理令牌；首次启动自动随机生成"));
        lines.add(new CommentedLine("  cluster:", "多服务端互联设置"));
        lines.add(new CommentedLine("    secret: " + quote(server.cluster.secret), "互联共享密钥；参与互联的实例需设为相同值"));
        List<Config.Peer> peers = server.cluster.peers;
        if (peers.isEmpty()) {
            lines.add(new CommentedLine("    peers: []", "其他实例的网页根地址；单服保持 []"));
        } else {
            lines.add(new CommentedLine("    peers:", "其他实例的网页根地址列表"));
            for (Config.Peer peer : peers) {
                lines.add(new CommentedLine("      - id: " + quote(peer.id), "对方实例的 server.id"));
                lines.add(new CommentedLine("        url: " + quote(peer.url), "对方管理网页根地址"));
            }
        }
        appendAligned(out, lines);
    }

    private static void renderBot(StringBuilder out, Config.Bot bot) {
        if (bot == null) {
            out.append("bot: null  # 本服务端实例只配置一个 QQ 机器人\n");
            return;
        }
        out.append("bot:  # 本服务端实例只配置一个 QQ 机器人\n");
        List<CommentedLine> lines = new ArrayList<>();
        lines.add(new CommentedLine("  id: " + quote(bot.id), "机器人标识，用于绑定记录与 OneBot 回调路径"));
        lines.add(new CommentedLine("  name: " + quote(bot.name), "机器人显示名称"));
        lines.add(new CommentedLine("  mode: " + ("official".equals(bot.mode) ? "official" : "onebot"),
                "接入方式：official（QQ 官方机器人）或 onebot（自建 OneBot 11）"));
        lines.add(new CommentedLine("  enabled: " + bot.enabled, "是否启用机器人"));
        lines.add(new CommentedLine("  connectDelay: " + duration(bot.connectDelay, "3000ms"),
                "服务端启动后首次连接前等待时间（如 3000ms、5s）"));
        if (bot.groups.isEmpty()) {
            lines.add(new CommentedLine("  groups: []", "已绑定群列表；官方填群 OpenID，OneBot 填群号"));
        } else {
            lines.add(new CommentedLine("  groups:", "已绑定群列表；可使用 /mcsqbot group bind 录入"));
            for (Config.Group group : bot.groups) {
                lines.add(new CommentedLine("    - id: " + quote(group.id), "实际群标识：官方群 OpenID 或 OneBot 数字群号"));
                lines.add(new CommentedLine("      qqNumber: " + quote(group.qqNumber), "绑定时录入的数字群 QQ 号"));
                lines.add(new CommentedLine("      name: " + quote(group.name), "QQ 消息进游戏时的前缀；留空显示 QQ"));
            }
        }
        lines.add(new CommentedLine("  official:", "QQ 官方机器人凭据（mode 为 official 时使用）"));
        lines.add(new CommentedLine("    appId: " + quote(bot.official.appId), "QQ 开放平台 AppID"));
        lines.add(new CommentedLine("    appSecret: " + quote(bot.official.appSecret), "QQ 开放平台 AppSecret"));
        lines.add(new CommentedLine("    reconnectInterval: " + duration(bot.official.reconnectInterval, "5s"),
                "Gateway 断线后的重连等待间隔"));
        lines.add(new CommentedLine("  onebot:", "自建 OneBot 11 连接配置（mode 为 onebot 时使用）"));
        lines.add(new CommentedLine("    apiUrl: " + quote(bot.onebot.apiUrl), "OneBot HTTP API 根地址"));
        lines.add(new CommentedLine("    accessToken: " + quote(bot.onebot.accessToken), "OneBot HTTP API Bearer Token"));
        lines.add(new CommentedLine("    eventSecret: " + quote(bot.onebot.eventSecret),
                "事件上报校验密钥（请求头 X-MCSQBot-Secret）"));
        lines.add(new CommentedLine("    healthCheckInterval: " + duration(bot.onebot.healthCheckInterval, "5s"),
                "OneBot HTTP API 可用性轮询间隔"));
        appendAligned(out, lines);
    }

    private static void renderRelay(StringBuilder out, Config.Relay relay) {
        out.append("relay:  # 消息双向转发与事件播报\n");
        List<CommentedLine> lines = new ArrayList<>();
        lines.add(new CommentedLine("  chat:", "聊天消息转发开关"));
        lines.add(new CommentedLine("    gameToQq: " + relay.chat.gameToQq, "转发游戏内玩家聊天到 QQ 群"));
        lines.add(new CommentedLine("    qqToGame: " + relay.chat.qqToGame, "转发 QQ 群消息到游戏公屏"));
        lines.add(new CommentedLine("    requireBinding: " + relay.chat.requireBinding, "仅已绑定白名单的玩家游戏聊天才转发到 QQ"));
        lines.add(new CommentedLine("  events:", "游戏与机器人状态事件通知"));
        lines.add(new CommentedLine("    achievements: " + relay.events.achievements, "转发玩家成就消息"));
        lines.add(new CommentedLine("    deaths: " + relay.events.deaths, "转发玩家死亡消息"));
        lines.add(new CommentedLine("    playerJoin: " + relay.events.playerJoin, "转发真人玩家加入消息"));
        lines.add(new CommentedLine("    playerLeave: " + relay.events.playerLeave, "转发真人玩家退出消息"));
        lines.add(new CommentedLine("    fakePlayerJoin: " + relay.events.fakePlayerJoin, "转发假人加入消息"));
        lines.add(new CommentedLine("    fakePlayerLeave: " + relay.events.fakePlayerLeave, "转发假人退出消息"));
        lines.add(new CommentedLine("    serverStart: " + relay.events.serverStart, "开服且机器人连上后通知已绑定群"));
        lines.add(new CommentedLine("    serverStop: " + relay.events.serverStop, "关服时向游戏玩家与已绑定群发送通知"));
        lines.add(new CommentedLine("    botDisconnect: " + relay.events.botDisconnect, "机器人意外断线恢复后在游戏内提示"));
        lines.add(new CommentedLine("  players:", "玩家进退防刷屏与假人识别"));
        lines.add(new CommentedLine("    joinCooldownSeconds: " + relay.players.joinCooldownSeconds,
                "退出后此秒数内重进不再重复播报加入"));
        lines.add(new CommentedLine("    leaveDelaySeconds: " + relay.players.leaveDelaySeconds,
                "真人退出播报延迟秒数；期间重进则取消播报"));
        lines.add(new CommentedLine("    fakeDetection: " + quote(relay.players.fakeDetection),
                "假人识别模式：auto、prefix 或 unbound"));
        lines.add(new CommentedLine("    fakePrefix: " + quote(relay.players.fakePrefix),
                "prefix 模式下用于判定假人的名称前缀"));
        lines.add(new CommentedLine("  filters:", "正则消息过滤规则"));
        if (relay.filters.ignorePatterns.isEmpty()) {
            lines.add(new CommentedLine("    ignorePatterns: []", "命中任一正则的聊天消息不转发"));
        } else {
            lines.add(new CommentedLine("    ignorePatterns:", "命中任一正则的聊天消息不转发"));
            for (String pattern : relay.filters.ignorePatterns) {
                lines.add(new CommentedLine("      - " + quote(pattern), "匹配消息全文则跳过转发"));
            }
        }
        if (relay.filters.deathIgnorePatterns.isEmpty()) {
            lines.add(new CommentedLine("    deathIgnorePatterns: []", "死亡消息过滤正则；如 [\".*摔死了.*\"]"));
        } else {
            lines.add(new CommentedLine("    deathIgnorePatterns:", "死亡消息命中任一正则时不转发到 QQ"));
            for (String pattern : relay.filters.deathIgnorePatterns) {
                lines.add(new CommentedLine("      - " + quote(pattern), "匹配死亡消息全文"));
            }
        }
        appendAligned(out, lines);
    }

    private static void renderCommands(StringBuilder out, Config.Commands commands) {
        out.append("commands:  # QQ 群指令系统\n");
        List<CommentedLine> lines = new ArrayList<>();
        lines.add(new CommentedLine("  prefix: " + quote(commands.prefix), "群指令前缀，默认 /"));
        lines.add(new CommentedLine("  registerOfficial: " + commands.registerOfficial,
                "是否同步官方 QQ 机器人的斜杠指令面板（需 prefix 为 /）"));
        lines.add(new CommentedLine("  requireMention: " + commands.requireMention, "执行群指令前是否必须 @机器人"));
        lines.add(new CommentedLine("  adminOnly: " + commands.adminOnly,
                "限制在线查询等管理向指令；白名单绑定及本人查询/解绑不受限"));
        if (commands.admins.isEmpty()) {
            lines.add(new CommentedLine("  admins: []", "已授权群管理列表；可使用 /mcsqbot admin bind 录入"));
        } else {
            lines.add(new CommentedLine("  admins:", "已授权群管理列表（用于无群角色权限的官方机器人）"));
            for (Config.Admin admin : commands.admins) {
                lines.add(new CommentedLine("    - id: " + quote(admin.id), "实际成员标识：官方 OpenID 或 OneBot QQ 号"));
                lines.add(new CommentedLine("      qqNumber: " + quote(admin.qqNumber), "绑定时填写的数字 QQ 号"));
            }
        }
        lines.add(new CommentedLine("  builtin:", "内置群指令开关与别名"));
        lines.add(new CommentedLine("    help:", "图片帮助指令"));
        lines.add(new CommentedLine("      enabled: " + commands.builtin.help.enabled, "是否启用"));
        lines.add(new CommentedLine("      name: " + quote(commands.builtin.help.name), "指令名，默认 help"));
        lines.add(new CommentedLine("    list:", "在线玩家、TPS 和 MSPT 图片查询指令"));
        lines.add(new CommentedLine("      enabled: " + commands.builtin.list.enabled, "是否启用"));
        lines.add(new CommentedLine("      name: " + quote(commands.builtin.list.name), "指令名，默认 list"));
        lines.add(new CommentedLine("    unbind:", "白名单解绑指令；非管理员只能解绑自己的账号"));
        lines.add(new CommentedLine("      enabled: " + commands.builtin.unbind.enabled, "是否启用"));
        lines.add(new CommentedLine("      name: " + quote(commands.builtin.unbind.name), "指令名，默认 白名单解绑"));
        lines.add(new CommentedLine("    queryBindings:", "白名单查询指令；加 全部 可查完整绑定表（需管理员）"));
        lines.add(new CommentedLine("      enabled: " + commands.builtin.queryBindings.enabled, "是否启用"));
        lines.add(new CommentedLine("      name: " + quote(commands.builtin.queryBindings.name), "指令名，默认 白名单查询"));
        lines.add(new CommentedLine("  execution:", "群内执行 Minecraft 服务端指令（以控制台权限执行）"));
        lines.add(new CommentedLine("    enabled: " + commands.execution.enabled, "总开关，默认关闭"));
        lines.add(new CommentedLine("    adminOnly: " + commands.execution.adminOnly, "仅群管理员或已绑定管理账号可使用，默认开启"));
        lines.add(new CommentedLine("    presetsEnabled: " + commands.execution.presetsEnabled,
                "是否启用 /指令 与指令预设管理（保存在 command-presets.yml）"));
        lines.add(new CommentedLine("    allowDirect: " + commands.execution.allowDirect,
                "是否允许直接输入 /指令执行 <Minecraft指令>，默认关闭"));
        appendAligned(out, lines);
    }

    private static void renderWhitelist(StringBuilder out, Config.Whitelist whitelist) {
        out.append("whitelist:  # QQ 账号绑定与原版白名单同步\n");
        appendAligned(out, List.of(
                new CommentedLine("  enabled: " + whitelist.enabled,
                        "开启后可使用 /白名单绑定 <QQ号> <游戏ID>"),
                new CommentedLine("  syncVanilla: " + whitelist.syncVanilla,
                        "绑定/解绑时同步执行 whitelist add/remove（需在 server.properties 开启 white-list=true）"),
                new CommentedLine("  unbindOnGroupLeave: " + whitelist.unbindOnGroupLeave,
                        "成员退群或被移出时自动解绑（官方机器人需群成员事件权限）"),
                new CommentedLine("  maxBindingsPerQq: " + whitelist.maxBindingsPerQq,
                        "单个 QQ 成员最多绑定的游戏账号数量")));
    }

    private static void renderKeywords(StringBuilder out, Config.Keywords keywords) {
        out.append("keywords:  # QQ 群与游戏聊天关键词自动回复\n");
        appendAligned(out, List.of(
                new CommentedLine("  enabled: " + keywords.enabled,
                        "总开关；具体规则与群内管理权限保存在同目录 keywords.yml")));
    }

    record CommentedLine(String text, String comment) { }

    static void appendAligned(StringBuilder out, List<CommentedLine> lines) {
        int commentColumn = lines.stream().filter(line -> !line.comment().isEmpty())
                .mapToInt(line -> displayWidth(line.text())).max().orElse(0) + 2;
        for (CommentedLine line : lines) {
            out.append(line.text());
            if (!line.comment().isEmpty()) {
                out.append(" ".repeat(commentColumn - displayWidth(line.text()))).append("# ").append(line.comment());
            }
            out.append('\n');
        }
    }

    static int displayWidth(String value) {
        return value.codePoints().map(cp -> {
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL
                    || cp >= 0xFF01 && cp <= 0xFF60 || cp >= 0xFFE0 && cp <= 0xFFE6 ? 2 : 1;
        }).sum();
    }

    private static String quote(String value) { return Store.JSON.toJson(value == null ? "" : value); }
    private static String duration(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
    private static String string(Object value) { return value == null ? "" : value.toString(); }
}
