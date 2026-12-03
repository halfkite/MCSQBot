package cn.mcsqbot;

import com.google.gson.JsonElement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class StoreTest {
    @TempDir Path dir;

    @Test void exampleYamlUsesV2SchemaSingleBotAndConfiguredCommands() throws Exception {
        String source = Files.readString(Path.of("config.example.yml"));
        Config example = ConfigFile.parse(source);
        assertEquals(Config.CURRENT_VERSION, example.configVersion);
        assertNotNull(example.bot);
        assertEquals("bot1", example.bot.id);
        assertEquals("official", example.bot.mode);
        assertEquals(1, example.bot.groups.size());
        assertEquals("主群", example.bot.groups.getFirst().name);
        assertEquals("/", example.commands.prefix);
        assertEquals("list", example.commands.builtin.list.name);
        assertEquals("5s", example.bot.onebot.healthCheckInterval);
        assertTrue(example.commands.builtin.help.enabled);
        assertFalse(example.commands.execution.enabled);
        assertTrue(example.commands.execution.adminOnly);
        assertFalse(example.commands.execution.presetsEnabled);
        assertFalse(example.commands.execution.allowDirect);
        assertFalse(example.keywords.enabled);
        assertFalse(example.relay.events.botDisconnect);
        assertTrue(example.whitelist.enabled);
        assertTrue(example.whitelist.unbindOnGroupLeave);
        assertEquals(2, example.whitelist.maxBindingsPerQq);
        assertTrue(example.whitelist.syncVanilla);
        assertTrue(ConfigFile.missingOptions(source, example).isEmpty());
    }

    @Test void existingYamlIsBackedUpAndCompletedWhenNewOptionsAreMissing() throws Exception {
        new Store(dir);
        Path file = dir.resolve("config.yml");
        String old = Files.readString(file)
                .replaceAll("(?m)^    botDisconnect:.*\\R", "")
                .replaceAll("(?m)^  unbindOnGroupLeave:.*\\R", "")
                .replaceAll("(?m)^    help:.*\\R      enabled:.*\\R      name:.*\\R", "");
        Files.writeString(file, old.replace("name: \"Minecraft\"", "name: \"自定义服\""));
        Store upgraded = new Store(dir);
        String updated = Files.readString(file);
        assertEquals("自定义服", upgraded.config.server.name);
        assertTrue(updated.contains("botDisconnect: false"));
        assertTrue(updated.contains("unbindOnGroupLeave: false"));
        assertTrue(updated.contains("    help:"));
        assertTrue(updated.contains("configVersion: 2"));
        try (var paths = Files.list(dir)) {
            assertEquals(1, paths.filter(path -> path.getFileName().toString().contains("before-update-")).count());
        }
        new Store(dir);
        try (var paths = Files.list(dir)) {
            assertEquals(1, paths.filter(path -> path.getFileName().toString().contains("before-update-")).count());
        }
    }

    @Test void legacyV1YamlMigratesCleanlyIntoV2WithBackupAndIdempotency() throws Exception {
        String legacyV1 = """
                commands:
                  prefix: "!"
                  registerOfficial: false
                  requireMention: true
                  adminOnly: true
                  adminIds:
                    - id: "admin-openid"
                      qqNumber: "88888"
                  execution:
                    enabled: true
                    adminOnly: true
                  help:
                    enabled: true
                    name: "help"
                  list:
                    enabled: true
                    name: "online"
                  unbind:
                    enabled: true
                    name: "解绑白名单"
                  myBindings:
                    enabled: true
                    name: "我的白名单"
                bot:
                  id: "bot1"
                  name: "自建机器人"
                  mode: qq
                  enabled: true
                  autoConnecttime: 2000ms
                  reconnectInterval: 10s
                  appId: ""
                  appSecret: ""
                  groups:
                    - id: "998877"
                      qqNumber: "998877"
                      name: "主群"
                  oneBotApi: "http://127.0.0.1:3001"
                  oneBotToken: "ob-token"
                  oneBotEventSecret: "ob-secret"
                  reconnect: 8
                instance:
                  serverId: "survival-1"
                  serverName: "生存服"
                  listenHost: "127.0.0.1"
                  listenPort: 8778
                  adminToken: "admin-token-123"
                  peerSecret: "peer-secret-123"
                  peers:
                    - id: "creative"
                      url: "http://127.0.0.1:8779"
                relay:
                  gameChat: true
                  qqChat: false
                  achievements: true
                  deathMessages: false
                  playerJoin: true
                  playerLeave: true
                  fakePlayerJoin: false
                  fakePlayerLeave: false
                  disconnectNotice: true
                  serverStartNotice: true
                  serverStopNotice: false
                  joinMessageCooldownSeconds: 45
                  playerLeaveDelaySeconds: 5
                  fakePlayerDetection: "prefix"
                  fakePlayerPrefix: "ai_"
                  requireBindingForChat: true
                  ignorePatterns:
                    - "^!!.*"
                  deathIgnorePatterns: []
                keywords:
                  enabled: true
                whitelist:
                  enabled: true
                  syncVanillaWhitelist: true
                  unbindOnGroupLeave: true
                  maxBindingsPerQq: 3
                groupCommands:
                  enabled: true
                  allowDirectExecution: true
                """;
        Files.writeString(dir.resolve("config.yml"), legacyV1);
        Store migrated = new Store(dir);
        Config c = migrated.config;
        assertEquals(Config.CURRENT_VERSION, c.configVersion);
        assertEquals("survival-1", c.server.id);
        assertEquals("生存服", c.server.name);
        assertEquals(8778, c.server.web.port);
        assertEquals("admin-token-123", c.server.web.adminToken);
        assertEquals("peer-secret-123", c.server.cluster.secret);
        assertEquals(1, c.server.cluster.peers.size());
        assertEquals("creative", c.server.cluster.peers.getFirst().id);

        assertNotNull(c.bot);
        assertEquals("onebot", c.bot.mode);
        assertEquals("2000ms", c.bot.connectDelay);
        assertEquals("10s", c.bot.official.reconnectInterval);
        assertEquals("http://127.0.0.1:3001", c.bot.onebot.apiUrl);
        assertEquals("ob-token", c.bot.onebot.accessToken);
        assertEquals("ob-secret", c.bot.onebot.eventSecret);
        assertEquals("8s", c.bot.onebot.healthCheckInterval);
        assertEquals(1, c.bot.groups.size());
        assertEquals("主群", c.bot.groups.getFirst().name);

        assertTrue(c.relay.chat.gameToQq);
        assertFalse(c.relay.chat.qqToGame);
        assertTrue(c.relay.chat.requireBinding);
        assertFalse(c.relay.events.deaths);
        assertTrue(c.relay.events.botDisconnect);
        assertFalse(c.relay.events.serverStop);
        assertEquals(45, c.relay.players.joinCooldownSeconds);
        assertEquals(5, c.relay.players.leaveDelaySeconds);
        assertEquals("prefix", c.relay.players.fakeDetection);
        assertEquals("ai_", c.relay.players.fakePrefix);

        assertEquals("!", c.commands.prefix);
        assertEquals("admin-openid", c.commands.admins.getFirst().id);
        assertEquals("88888", c.commands.admins.getFirst().qqNumber);
        assertEquals("online", c.commands.builtin.list.name);
        assertEquals("白名单解绑", c.commands.builtin.unbind.name);
        assertEquals("白名单查询", c.commands.builtin.queryBindings.name);
        assertTrue(c.commands.execution.enabled);
        assertTrue(c.commands.execution.presetsEnabled);
        assertTrue(c.commands.execution.allowDirect);

        assertTrue(c.whitelist.enabled);
        assertTrue(c.whitelist.syncVanilla);
        assertTrue(c.whitelist.unbindOnGroupLeave);
        assertEquals(3, c.whitelist.maxBindingsPerQq);
        assertTrue(c.keywords.enabled);

        String written = Files.readString(dir.resolve("config.yml"));
        assertTrue(written.contains("configVersion: 2"));
        assertFalse(written.contains("instance:"));
        assertFalse(written.contains("groupCommands:"));
        assertTrue(ConfigFile.missingOptions(written, c).isEmpty());
        try (var paths = Files.list(dir)) {
            assertEquals(1, paths.filter(path -> path.getFileName().toString().contains("before-update-")).count());
        }
        new Store(dir);
        try (var paths = Files.list(dir)) {
            assertEquals(1, paths.filter(path -> path.getFileName().toString().contains("before-update-")).count());
        }
    }

    @Test void legacyQqhtDirectoryMigratesToMcsqbotPreservingBackup() throws Exception {
        Path legacyDir = dir.resolve("qqht");
        Path targetDir = dir.resolve("mcsqbot");
        Store legacyStore = new Store(legacyDir);
        legacyStore.config.server.name = "旧目录服";
        legacyStore.saveConfig();

        Store.migrateLegacyDirectoryIfNeeded(legacyDir, targetDir);
        assertTrue(Files.exists(legacyDir.resolve("config.yml")));
        assertTrue(Files.exists(targetDir.resolve("config.yml")));
        Store migrated = new Store(targetDir);
        assertEquals("旧目录服", migrated.config.server.name);
    }

    @Test void oldDefaultWhitelistCommandNamesAreMigratedInSavedConfig() throws Exception {
        new Store(dir);
        Path file = dir.resolve("config.yml");
        String old = Files.readString(file).replace("name: \"白名单解绑\"", "name: \"解绑白名单\"")
                .replace("name: \"白名单查询\"", "name: \"我的白名单\"");
        Files.writeString(file, old);
        Store upgraded = new Store(dir);
        assertEquals("白名单解绑", upgraded.config.commands.builtin.unbind.name);
        assertEquals("白名单查询", upgraded.config.commands.builtin.queryBindings.name);
        assertTrue(Files.readString(file).contains("name: \"白名单查询\""));
    }

    @Test void generatedYamlRoundTripsEveryConfigField() throws Exception {
        Config config = Config.withExamples();
        config.server.web.adminToken = "example-token";
        config.server.cluster.secret = "example-peer-secret";
        Config parsed = ConfigFile.parse(ConfigFile.render(config));
        assertEquals(Store.JSON.toJsonTree(config), Store.JSON.toJsonTree(parsed));
    }

    @Test void legacyRootServerOptionsMigrateIntoServerSection() throws Exception {
        String old = """
                serverId: "legacy-server"
                serverName: "Legacy"
                listenHost: "127.0.0.1"
                listenPort: 8777
                adminToken: "admin-token"
                peerSecret: "peer-secret"
                peers: []
                """;
        Config migrated = ConfigFile.parse(old);
        assertEquals("legacy-server", migrated.server.id);
        assertEquals("Legacy", migrated.server.name);
        String rendered = ConfigFile.render(migrated);
        assertTrue(rendered.contains("server:  # 本服务端实例与多服互联配置"));
        assertTrue(rendered.contains("  id: \"legacy-server\""));
        assertFalse(rendered.lines().anyMatch(line -> line.startsWith("serverId:")));
    }

    @Test void legacyBindingsJsonMovesIntoWhitelistYaml() throws Exception {
        Files.createDirectories(dir);
        Store.Binding binding = new Store.Binding("bot1", "member-a",
                "00000000-0000-0000-0000-000000000001", "Player1");
        Files.writeString(dir.resolve("bindings.json"), Store.JSON.toJson(java.util.List.of(binding)));
        Store migrated = new Store(dir);
        assertEquals(1, migrated.bindings.size());
        assertTrue(Files.exists(dir.resolve("bindings.json")));
        assertTrue(Files.readString(dir.resolve("whitelist.yml")).contains("Player1"));
        assertEquals(1, new Store(dir).bindings.size());
    }

    @Test void oldWhitelistYamlAddsQqNumberAndPreservesBinding() throws Exception {
        new Store(dir);
        Path file = dir.resolve("whitelist.yml");
        Files.writeString(file, """
                bindings:
                  - provider: "bot1"
                    qqId: "12345678"
                    uuid: "00000000-0000-0000-0000-000000000001"
                    gameName: "Player1"
                """);
        Store upgraded = new Store(dir);
        assertEquals("12345678", upgraded.bindings.values().iterator().next().qqNumber());
        assertTrue(Files.readString(file).contains("qqNumber: \"12345678\""));
        try (var paths = Files.list(dir)) {
            assertEquals(1, paths.filter(path -> path.getFileName().toString().startsWith("whitelist.yml.before-update-")).count());
        }
    }

    @Test void helpImageListsEachEnabledCommand() throws Exception {
        Config config = new Config();
        config.whitelist.enabled = true;
        assertEquals(5, HelpImage.rows(config).size());
        assertTrue(HelpImage.rows(config).stream().anyMatch(row -> row.usage().equals("/白名单绑定 <QQ号> <游戏ID>")));
        byte[] png = HelpImage.render(config);
        assertArrayEquals(new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47}, java.util.Arrays.copyOf(png, 4));
        config.commands.builtin.unbind.enabled = false;
        assertEquals(4, HelpImage.rows(config).size());
    }

    @Test void qqMentionCommandsAndDisplayNamesDoNotExposeMemberOpenIds() {
        assertEquals("/list", QqMessageText.normalize("@机器人 /list", true));
        assertEquals("/白名单查询", QqMessageText.normalize("<@!bot-openid> /白名单查询", true));
        assertEquals("/help", QqMessageText.normalize("[CQ:at,qq=123456] /help", true));
        assertEquals("/list", QqMessageText.normalize("@机器人\u00a0/list", true));
        assertEquals("小明同学五", Bridge.shortNickname("小明同学五六七"));
        assertEquals("群成员", Bridge.shortNickname(""));
        Store.Binding first = new Store.Binding("bot1", "member-openid",
                "00000000-0000-0000-0000-000000000001", "PlayerA");
        assertEquals("小明同学五", Bridge.displayQqAuthor(java.util.List.of(), "bot1", "member-openid", "小明同学五六七"));
        assertEquals("PlayerA", Bridge.displayQqAuthor(java.util.List.of(first), "bot1", "member-openid", "小明同学五六七"));
    }

    @Test void deathFilterMatchesConfiguredRegexOnly() {
        Config config = new Config();
        config.relay.filters.deathIgnorePatterns.add(".*摔死了.*");
        assertTrue(McsqBotMod.ignoredDeath(config, "Steve 摔死了"));
        assertFalse(McsqBotMod.ignoredDeath(config, "Steve 被僵尸杀死"));
    }

    @Test void keywordRulesReplyOnceWithConfiguredMatchMode() {
        java.util.List<Config.KeywordRule> rules = new java.util.ArrayList<>();
        Config.KeywordRule first = new Config.KeywordRule();
        first.keyword = "菜单"; first.reply = "发送 /help";
        rules.add(first);
        Config.KeywordRule second = new Config.KeywordRule();
        second.keyword = "菜单"; second.reply = "第二条";
        rules.add(second);
        assertEquals("发送 /help", KeywordReplies.reply(rules, "查看菜单"));
        rules.remove(second);
        first.match = "exact";
        assertNull(KeywordReplies.reply(rules, "查看菜单"));
        assertEquals("发送 /help", KeywordReplies.reply(rules, "菜单"));
        first.match = "regex"; first.keyword = "^菜.下$";
        assertEquals("发送 /help", KeywordReplies.reply(rules, "菜单下"));
    }

    @Test void keywordRulesMoveFromMainConfigToSeparateYaml() throws Exception {
        new Store(dir);
        Path main = dir.resolve("config.yml");
        Path separate = dir.resolve("keywords.yml");
        assertTrue(Files.readString(separate).contains("allowGroupAdd: false"));
        assertTrue(Files.readString(separate).contains("adminOnly: true"));
        Files.delete(separate);
        String legacy = Files.readString(main).replaceFirst(
                "(?m)^  enabled: false[ \\t]+# 总开关；具体规则.*$",
                "  enabled: false\n  rules:\n    - keyword: \"菜单\"\n      match: contains\n      reply: \"发送 /help\"");
        Files.writeString(main, legacy);
        Store migrated = new Store(dir);
        assertEquals("发送 /help", KeywordReplies.reply(migrated.keywords.data.rules, "菜单"));
        assertFalse(Files.readString(main).contains("  rules:"));
        assertTrue(Files.readString(separate).contains("keyword: \"菜单\""));
        try (var paths = Files.list(dir)) {
            assertEquals(1, paths.filter(path -> path.getFileName().toString().startsWith("config.yml.before-update-")).count());
        }
    }

    @Test void commandPresetsPersistAndReplaceByName() throws Exception {
        CommandPresetStore presets = new CommandPresetStore(dir.resolve("command-presets.yml"));
        assertTrue(Files.readString(dir.resolve("command-presets.yml")).contains("presets: []"));
        assertFalse(presets.add("维护", "say server maintenance"));
        assertTrue(presets.add("维护", "/say server is ready"));
        assertEquals("say server is ready", presets.find("维护").command());
        presets.reload();
        assertEquals("say server is ready", presets.find("维护").command());
        assertTrue(presets.remove("维护"));
        assertFalse(presets.remove("维护"));
        assertThrows(IllegalArgumentException.class, () -> CommandPresetStore.normalizeCommand("say one\nsay two"));
    }

    @Test void commandExecutionIsDisabledByDefaultAndPresetEditingRequiresAdmin() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true;
        bot.groups.add(new Config.Group("group-a", "", ""));
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.bridge = new Bridge(store, null, mod);
        LinkedBlockingQueue<String> replies = new LinkedBlockingQueue<>();
        mod.bridge.bots = Map.of(bot.id, new QqAdapter() {
            @Override public void sendGame(Bridge.Event event) { }
            @Override public void reply(String group, String message, String replyId) { replies.add(message); }
        });

        assertFalse(store.config.commands.execution.enabled);
        assertTrue(store.config.commands.execution.adminOnly);
        assertFalse(store.config.commands.execution.presetsEnabled);
        assertFalse(store.config.commands.execution.allowDirect);
        mod.handleQq(bot.id, "group-a", "member-a", "成员", "/指令执行 say blocked", "m1", true, false);
        assertEquals("指令功能未开启；请在 config.yml 的 commands.execution.enabled 中开启",
                replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));

        store.config.commands.execution.enabled = true;
        mod.handleQq(bot.id, "group-a", "member-admin", "管理员", "/指令预设列表", "m2", true, true);
        assertEquals("指令预设模块未开启；请在 config.yml 的 commands.execution.presetsEnabled 中开启",
                replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        store.config.commands.execution.presetsEnabled = true;
        mod.handleQq(bot.id, "group-a", "member-a", "成员", "/指令预设添加 greet say hello", "m2b", true, false);
        assertEquals("仅群管理员或已绑定的管理账号可以使用指令功能",
                replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(store.commandPresets.list().isEmpty());

        mod.handleQq(bot.id, "group-a", "member-admin", "管理员", "/指令预设添加 greet say hello", "m3", true, true);
        assertEquals("已添加指令预设：greet", replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("say hello", new CommandPresetStore(dir.resolve("command-presets.yml")).find("greet").command());
        mod.handleQq(bot.id, "group-a", "member-admin", "管理员", "/指令 greet", "m4", true, true);
        assertEquals("Minecraft 服务端尚未就绪，指令未执行", replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        mod.handleQq(bot.id, "group-a", "member-admin", "管理员", "/指令执行 say direct", "m4b", true, true);
        assertEquals("直接输入 Minecraft 指令未开启；请在 config.yml 的 commands.execution.allowDirect 中开启",
                replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        store.config.commands.execution.allowDirect = true;
        mod.handleQq(bot.id, "group-a", "member-admin", "管理员", "/指令执行 say direct", "m5", true, true);
        assertEquals("Minecraft 服务端尚未就绪，指令未执行", replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        mod.handleQq(bot.id, "group-a", "member-admin", "管理员", "/指令预设列表", "m6", true, true);
        assertEquals("指令预设：greet", replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        mod.handleQq(bot.id, "group-a", "member-admin", "管理员", "/指令预设删除 greet", "m7", true, true);
        assertEquals("已删除指令预设：greet", replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(McsqBotMod.isKnownQqCommand(store.config.commands, "指令执行"));
        assertTrue(McsqBotMod.isKnownQqCommand(store.config.commands, "指令预设添加"));
    }

    @Test void commandPanelAndHelpOnlyListExecutionWhenEnabled() {
        Config config = new Config();
        assertFalse(OfficialCommandPanel.items(config).asList().stream().anyMatch(item ->
                "指令执行".equals(item.getAsJsonObject().get("name").getAsString())));
        assertFalse(HelpImage.rows(config).stream().anyMatch(row -> row.usage().startsWith("/指令")));

        config.commands.execution.enabled = true;
        config.commands.execution.adminOnly = true;
        assertFalse(OfficialCommandPanel.items(config).asList().stream().anyMatch(item ->
                "指令执行".equals(item.getAsJsonObject().get("name").getAsString())));
        config.commands.execution.presetsEnabled = true;
        assertTrue(OfficialCommandPanel.items(config).asList().stream().anyMatch(item ->
                "指令".equals(item.getAsJsonObject().get("name").getAsString())
                        && item.getAsJsonObject().get("only_admin").getAsBoolean()));
        assertFalse(OfficialCommandPanel.items(config).asList().stream().anyMatch(item ->
                "指令执行".equals(item.getAsJsonObject().get("name").getAsString())));
        assertFalse(HelpImage.rows(config).stream().anyMatch(row -> row.usage().equals("/指令执行 <具体指令>")));
        config.commands.execution.allowDirect = true;
        assertTrue(OfficialCommandPanel.items(config).asList().stream().anyMatch(item ->
                "指令执行".equals(item.getAsJsonObject().get("name").getAsString())
                        && item.getAsJsonObject().get("only_admin").getAsBoolean()));
        assertTrue(HelpImage.rows(config).stream().anyMatch(row -> row.usage().equals("/指令执行 <具体指令>")));
        for (JsonElement item : OfficialCommandPanel.items(config)) {
            String name = item.getAsJsonObject().get("name").getAsString();
            String description = item.getAsJsonObject().get("desc").getAsString();
            assertTrue(name.codePoints().map(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN ? 2 : 1).sum() <= 14, name);
            assertTrue(description.codePoints().map(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN ? 2 : 1).sum() <= 30, description);
        }
    }

    @Test void keywordGroupEditingIsOffByDefaultAndAdminOnlyWhenEnabled() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true; bot.groups.add(new Config.Group("group-a", "", ""));
        McsqBotMod mod = new McsqBotMod(); mod.store = store; mod.bridge = new Bridge(store, null, mod);
        AtomicReference<String> response = new AtomicReference<>();
        mod.bridge.bots = Map.of(bot.id, new QqAdapter() {
            @Override public void sendGame(Bridge.Event event) { }
            @Override public void reply(String group, String message, String replyId) { response.set(message); }
        });
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/关键词添加 菜单 发送帮助", "m1", false, false);
        assertTrue(response.get().contains("未开启"));
        assertTrue(store.keywords.data.rules.isEmpty());
        store.keywords.data.allowGroupAdd = true;
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/关键词添加 菜单 发送帮助", "m2", false, false);
        assertTrue(response.get().contains("只有群管理员"));
        store.config.commands.admins.add(new Config.Admin("member-a", ""));
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/关键词添加 菜单 发送帮助", "m2a", false, false);
        assertTrue(response.get().contains("已保存"));
        store.config.commands.admins.clear();
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/关键词添加 菜单 发送帮助", "m3", false, true);
        assertTrue(response.get().contains("已保存"));
        assertEquals("发送帮助", KeywordReplies.reply(store.keywords.data.rules, "查看菜单"));
        assertEquals("发送帮助", KeywordReplies.reply(new KeywordStore(dir.resolve("keywords.yml"), null).data.rules, "菜单"));
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/关键词删除 菜单", "m4", false, true);
        assertTrue(response.get().contains("已删除"));
        assertTrue(store.keywords.data.rules.isEmpty());
    }

    @Test void unknownSlashTextIsOrdinaryGroupChat() {
        Config.Commands commands = new Config.Commands();
        assertFalse(McsqBotMod.isKnownQqCommand(commands, "s"));
        assertFalse(McsqBotMod.isKnownQqCommand(commands, "关键词天气"));
        assertTrue(McsqBotMod.isKnownQqCommand(commands, "list"));
        assertTrue(McsqBotMod.isKnownQqCommand(commands, "关键词添加"));
    }

    @Test void unrenderableQqEmojisBecomeReadablePlaceholder() {
        assertEquals("你好[表情]！", QqMessageText.normalize("你好😀😂！", false));
        assertEquals("你好[表情]！", QqMessageText.normalize("你好[CQ:face,id=14]！", false));
        assertEquals("/s [表情]", QqMessageText.normalize("@机器人 /s 🌟", true));
        assertEquals("坏字[表情]", QqMessageText.normalize("坏字\uFFFD", false));
        com.google.gson.JsonObject oneBot = com.google.gson.JsonParser.parseString("""
                {"message":[{"type":"text","data":{"text":"你好"}},
                            {"type":"face","data":{"id":"14"}}]}
                """).getAsJsonObject();
        assertEquals("你好[表情]", WebPanel.oneBotMessage(oneBot));
    }

    @Test void officialGroupAdminUsesMemberRoleField() {
        com.google.gson.JsonObject author = new com.google.gson.JsonObject();
        author.addProperty("member_role", "admin");
        assertTrue(OfficialQq.isGroupAdmin(author));
        author.addProperty("member_role", "owner");
        assertTrue(OfficialQq.isGroupAdmin(author));
        author.addProperty("member_role", "member");
        assertFalse(OfficialQq.isGroupAdmin(author));
        KeywordStore.Data keywords = new KeywordStore.Data();
        keywords.allowGroupAdd = true;
        keywords.adminOnly = true;
        com.google.gson.JsonObject add = null;
        Config config = new Config();
        config.keywords.enabled = true;
        for (com.google.gson.JsonElement item : OfficialCommandPanel.items(config, keywords))
            if ("关键词添加".equals(item.getAsJsonObject().get("name").getAsString())) add = item.getAsJsonObject();
        assertNotNull(add);
        assertFalse(add.get("only_admin").getAsBoolean());
    }

    @Test void bindingQueryShowsOnlyTheSendersOwnAccountsAndUnbindCanBeDisabled() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true;
        bot.groups.add(new Config.Group("group-a", "", ""));
        store.config.whitelist.enabled = true;
        store.config.whitelist.syncVanilla = false;
        store.config.commands.adminOnly = true;
        store.config.commands.builtin.unbind.enabled = false;
        Store.Binding own = new Store.Binding(bot.id, "member-a", "00000000-0000-0000-0000-000000000001", "Player1");
        Store.Binding other = new Store.Binding(bot.id, "member-b", "00000000-0000-0000-0000-000000000002", "Player2");
        store.bindings.put(Store.bindingKey(own), own);
        store.bindings.put(Store.bindingKey(other), other);
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.bridge = new Bridge(store, null, mod);
        AtomicReference<String> reply = new AtomicReference<>();
        mod.bridge.bots = Map.of(bot.id, new QqAdapter() {
            @Override public void sendGame(Bridge.Event event) { }
            @Override public void reply(String group, String message, String replyId) { reply.set(message); }
        });
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/白名单查询", "m1", true, false);
        assertTrue(reply.get().contains("Player1"));
        assertFalse(reply.get().contains("Player2"));
        reply.set(null);
        mod.handleQq(bot.id, "group-a", "member-a", "A", "@机器人 /白名单查询", "m1a", true, false);
        assertTrue(reply.get().contains("Player1"));
        store.config.relay.chat.qqToGame = false;
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/白名单解绑 Player1", "m2", true, false);
        assertEquals(2, store.bindings.size());
    }

    @Test void directWhitelistBindingUsesTwoArgumentsAndPersistsToYaml() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true; bot.groups.add(new Config.Group("group-a", "", ""));
        store.config.whitelist.enabled = true;
        store.config.whitelist.syncVanilla = false;
        store.config.commands.adminOnly = true;
        McsqBotMod mod = new McsqBotMod();
        mod.store = store; mod.bridge = new Bridge(store, null, mod);
        mod.gameIdResolver = name -> java.util.Optional.of(new net.minecraft.server.players.NameAndId(
                java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), name));
        java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(2);
        AtomicReference<String> reply = new AtomicReference<>();
        mod.bridge.bots = Map.of(bot.id, new QqAdapter() {
            @Override public void sendGame(Bridge.Event event) { }
            @Override public void reply(String group, String message, String replyId) {
                reply.set(message); answered.countDown();
            }
        });
        mod.handleQq(bot.id, "group-a", "member-a", "Member", "/白名单绑定 member-a Player1", "m0", true, false);
        assertTrue(reply.get().contains("用法"));
        assertTrue(store.bindings.isEmpty());
        mod.handleQq(bot.id, "group-a", "member-a", "Member", "/白名单绑定 12345678 Player1", "m1", true, false);
        assertTrue(answered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(reply.get().contains("已绑定"));
        Store.Binding saved = new Store(dir).bindings.values().iterator().next();
        assertEquals("Player1", saved.gameName());
        assertEquals("12345678", saved.qqNumber());
        assertEquals("member-a", saved.qqId());
        assertEquals("00000000-0000-0000-0000-000000000001", saved.uuid());
        String yaml = Files.readString(dir.resolve("whitelist.yml"));
        assertTrue(yaml.contains("qqId: \"member-a\""));
        assertTrue(yaml.contains("qqNumber: \"12345678\""));
    }

    @Test void whitelistBindingExplainsExistingOwnersAndShowsIdsAtLimit() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true; bot.groups.add(new Config.Group("group-a", "", ""));
        store.config.whitelist.enabled = true;
        store.config.whitelist.syncVanilla = false;
        store.config.whitelist.maxBindingsPerQq = 2;

        String uuid1 = "00000000-0000-0000-0000-000000000001";
        String uuid2 = "00000000-0000-0000-0000-000000000002";
        String uuid3 = "00000000-0000-0000-0000-000000000003";
        String uuid4 = "00000000-0000-0000-0000-000000000004";
        Map<String, net.minecraft.server.players.NameAndId> players = Map.of(
                "Player1", new net.minecraft.server.players.NameAndId(java.util.UUID.fromString(uuid1), "Player1"),
                "Player2", new net.minecraft.server.players.NameAndId(java.util.UUID.fromString(uuid2), "Player2"),
                "Player3", new net.minecraft.server.players.NameAndId(java.util.UUID.fromString(uuid3), "Player3"),
                "Player4", new net.minecraft.server.players.NameAndId(java.util.UUID.fromString(uuid4), "Player4"));
        LinkedBlockingQueue<String> replies = new LinkedBlockingQueue<>();
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.bridge = new Bridge(store, null, mod);
        mod.gameIdResolver = name -> java.util.Optional.ofNullable(players.get(name));
        mod.bridge.bots = Map.of(bot.id, new QqAdapter() {
            @Override public void sendGame(Bridge.Event event) { }
            @Override public void reply(String group, String message, String replyId) { replies.add(message); }
        });

        Store.Binding own = new Store.Binding(bot.id, "member-a", uuid1, "Player1", "11111111");
        store.bindings.put(Store.bindingKey(own), own);
        mod.handleQq(bot.id, "group-a", "member-a", "成员", "/白名单绑定 11111111 Player1", "m1", true, false);
        assertEquals("此ID已经被你绑定", replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));

        Store.Binding other = new Store.Binding(bot.id, "member-b", uuid2, "Player2", "22222222");
        store.bindings.put(Store.bindingKey(other), other);
        mod.handleQq(bot.id, "group-a", "member-a", "成员", "/白名单绑定 11111111 Player2", "m2", true, false);
        assertEquals("此ID已经被他人（QQ号：22222222）绑定", replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("member-b", store.bindings.get(Store.bindingKey(other)).qqId());

        Store.Binding secondOwn = new Store.Binding(bot.id, "member-a", uuid3, "Player3", "11111111");
        store.bindings.put(Store.bindingKey(secondOwn), secondOwn);
        mod.handleQq(bot.id, "group-a", "member-a", "成员", "/白名单绑定 11111111 Player4", "m3", true, false);
        assertEquals("此 QQ 成员已达到绑定上限（2）\n已绑定ID 分别是 Player1,Player3",
                replies.poll(5, java.util.concurrent.TimeUnit.SECONDS));
        assertFalse(store.bindings.containsKey(Store.bindingKey(
                new Store.Binding(bot.id, "member-a", uuid4, "Player4", "11111111"))));
    }

    @Test void nonAdminCanOnlyUnbindOwnWhitelist() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true; bot.groups.add(new Config.Group("group-a", "", ""));
        store.config.whitelist.enabled = true; store.config.whitelist.syncVanilla = false;
        Store.Binding own = new Store.Binding(bot.id, "member-a", "00000000-0000-0000-0000-000000000001", "Player1");
        Store.Binding other = new Store.Binding(bot.id, "member-b", "00000000-0000-0000-0000-000000000002", "Player2");
        store.bindings.put(Store.bindingKey(own), own); store.bindings.put(Store.bindingKey(other), other);
        McsqBotMod mod = new McsqBotMod(); mod.store = store; mod.bridge = new Bridge(store, null, mod);
        AtomicReference<String> reply = new AtomicReference<>();
        mod.bridge.bots = Map.of(bot.id, new QqAdapter() {
            @Override public void sendGame(Bridge.Event event) { }
            @Override public void reply(String group, String message, String replyId) { reply.set(message); }
        });
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/白名单解绑 Player2", "m1", true, false);
        assertTrue(reply.get().contains("只能解绑自己"));
        assertEquals(2, store.bindings.size());
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/白名单查询 全部", "m3", true, false);
        assertTrue(reply.get().contains("仅群管理员"));
        mod.handleQq(bot.id, "group-a", "member-a", "A", "/白名单解绑 Player1", "m2", true, false);
        assertEquals(1, store.bindings.size());
        assertEquals("member-b", store.bindings.values().iterator().next().qqId());
    }

    @Test void panelComparisonDetectsMissingExtraAndWrongCommands() {
        Config config = new Config();
        com.google.gson.JsonArray expected = OfficialCommandPanel.items(config);
        assertFalse(OfficialCommandPanel.needsCorrection(expected, expected.deepCopy()));
        com.google.gson.JsonArray platformReply = expected.deepCopy();
        for (com.google.gson.JsonElement element : platformReply)
            element.getAsJsonObject().remove("only_admin");
        assertFalse(OfficialCommandPanel.needsCorrection(expected, platformReply));
        assertTrue(OfficialCommandPanel.needsCorrection(expected, null));
        com.google.gson.JsonArray extra = expected.deepCopy();
        extra.add(OfficialCommandPanel.items(config).get(0));
        assertTrue(OfficialCommandPanel.needsCorrection(expected, extra));
        com.google.gson.JsonArray wrong = expected.deepCopy();
        wrong.get(0).getAsJsonObject().addProperty("desc", "wrong");
        assertTrue(OfficialCommandPanel.needsCorrection(expected, wrong));
        com.google.gson.JsonObject legacy = com.google.gson.JsonParser.parseString("""
                {"items":[
                  {"type":"command","name":"绑群","desc":"用口令绑定此群"},
                  {"type":"command","name":"绑管理","desc":"用口令绑定管理员"},
                  {"type":"command","name":"list","desc":"查询在线玩家与当天在线时长"},
                  {"type":"command","name":"绑定","desc":"绑定 Minecraft 游戏账号"},
                  {"type":"command","name":"解绑","desc":"解除 Minecraft 游戏账号绑定"}
                ]}
                """).getAsJsonObject();
        assertTrue(OfficialCommandPanel.isLegacyQqhtPanel(legacy));
        legacy.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("name", "other");
        assertFalse(OfficialCommandPanel.isLegacyQqhtPanel(legacy));
    }

    @Test void officialPanelSyncRepairsWrongItemsRemovesDuplicateAndCreatesMissingPanel() throws Exception {
        Config config = Config.withExamples();
        config.commands.registerOfficial = true;
        Config.Bot bot = config.bot; bot.official.appId = "test-app";
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.List<String> mutations = new java.util.ArrayList<>();
        AtomicReference<String> state = new AtomicReference<>("wrong");
        AtomicReference<com.google.gson.JsonObject> savedPanel = new AtomicReference<>();
        server.createContext("/v2/panels", exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if (!"GET".equals(method)) mutations.add(method + " " + path);
            if ("PUT".equals(method) || "POST".equals(method))
                savedPanel.set(com.google.gson.JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject());
            String body;
            if ("GET".equals(method) && "/v2/panels".equals(path)) {
                if ("missing".equals(state.get())) body = "{\"records\":[]}";
                else if ("legacy".equals(state.get())) body = """
                        {"records":[{"panel_id":"a","panel":{"items":[
                          {"type":"command","name":"绑群","desc":"用口令绑定此群"},
                          {"type":"command","name":"绑管理","desc":"用口令绑定管理员"},
                          {"type":"command","name":"list","desc":"查询在线玩家与当天在线时长"},
                          {"type":"command","name":"绑定","desc":"绑定 Minecraft 游戏账号"},
                          {"type":"command","name":"解绑","desc":"解除 Minecraft 游戏账号绑定"}
                        ]}}]}
                        """;
                else if (exchange.getRequestURI().getQuery().contains("cursor=second"))
                    body = "{\"records\":[{\"panel_id\":\"b\",\"panel\":{\"remark\":\"qqht:commands:v1:group\",\"items\":[]}}]}";
                else body = "{\"records\":[{\"panel_id\":\"a\",\"panel\":{\"remark\":\"qqht:commands:v1:group\",\"items\":[]}}],\"next_cursor\":\"second\"}";
            } else if ("GET".equals(method) && path.endsWith("/a"))
                body = "{\"panel\":" + (savedPanel.get() == null
                        ? "{\"remark\":\"qqht:commands:v1:group\",\"items\":[]}"
                        : savedPanel.get().getAsJsonObject("panel")) + "}";
            else if ("GET".equals(method) && path.endsWith("/c"))
                body = "{\"panel\":" + savedPanel.get().getAsJsonObject("panel") + "}";
            else if ("POST".equals(method)) body = "{\"panel_id\":\"c\"}";
            else body = "{}";
            byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v2/panels";
            OfficialCommandPanel.sync(bot, config, java.net.http.HttpClient.newHttpClient(), "test-token", base);
            assertEquals(java.util.List.of("PUT /v2/panels/a", "DELETE /v2/panels/b"), mutations);
            assertEquals("mcsqbot:commands:v1:group",
                    savedPanel.get().getAsJsonObject("panel").get("remark").getAsString());
            mutations.clear(); state.set("missing");
            OfficialCommandPanel.sync(bot, config, java.net.http.HttpClient.newHttpClient(), "test-token", base);
            assertEquals(java.util.List.of("POST /v2/panels"), mutations);
            mutations.clear(); savedPanel.set(null); state.set("legacy");
            OfficialCommandPanel.sync(bot, config, java.net.http.HttpClient.newHttpClient(), "test-token", base);
            assertEquals(java.util.List.of("PUT /v2/panels/a"), mutations);
        } finally { server.stop(0); }
    }

    @Test void completeBindingTableRendersAsPng() throws Exception {
        byte[] png = BindingTableImage.renderPages("测试服", java.util.List.of(
                new Store.Binding("bot1", "member-a", "00000000-0000-0000-0000-000000000001", "Player1", "12345678"))).getFirst();
        assertArrayEquals(new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47}, java.util.Arrays.copyOf(png, 4));
    }

    @Test void groupLeaveUnbindsOnlyWhenEnabledAndInConfiguredGroup() throws Exception {
        Store store = new Store(dir);
        store.config.whitelist.enabled = true;
        store.config.whitelist.syncVanilla = false;
        Config.Bot bot = store.config.bot;
        bot.enabled = true;
        bot.groups.add(new Config.Group("group-a", "", ""));
        Store.Binding binding = new Store.Binding(bot.id, "member-a",
                "00000000-0000-0000-0000-000000000001", "Player1");
        store.bindings.put(Store.bindingKey(binding), binding);
        store.saveBindings();
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.bridge = new Bridge(store, null, mod);
        mod.handleGroupLeave(bot.id, "group-a", "member-a");
        assertEquals(1, store.bindings.size());
        store.config.whitelist.unbindOnGroupLeave = true;
        mod.handleGroupLeave(bot.id, "other-group", "member-a");
        assertEquals(1, store.bindings.size());
        mod.handleGroupLeave(bot.id, "group-a", "member-a");
        assertTrue(store.bindings.isEmpty());
        assertTrue(new Store(dir).bindings.isEmpty());
    }

    @Test void configAndBindingSurviveRestart() throws Exception {
        Store first = new Store(dir);
        assertTrue(Files.readString(dir.resolve("whitelist.yml")).contains("bindings: []"));
        assertFalse(first.config.server.web.adminToken.isBlank());
        assertFalse(first.config.server.cluster.secret.isBlank());
        assertNotEquals(first.config.server.web.adminToken, first.config.server.cluster.secret);
        assertNotNull(first.config.bot);
        assertEquals("bot1", first.config.bot.id);
        assertFalse(first.config.bot.enabled);
        String generated = Files.readString(dir.resolve("config.yml"));
        assertTrue(generated.indexOf("server:") < generated.indexOf("bot:"));
        assertTrue(generated.contains("configVersion: 2"));
        assertTrue(generated.contains("  id: \"server-1\""));
        assertFalse(generated.lines().anyMatch(line -> line.startsWith("serverId:")));
        assertTrue(generated.lines().anyMatch(line -> line.stripLeading().startsWith("enabled: false")
                && line.contains("# 是否启用机器人")));
        first.config.server.id = "test-server";
        first.config.commands.prefix = "!";
        first.config.commands.builtin.list.name = "online";
        first.saveConfig();
        Store.Binding binding = new Store.Binding("official", "opaque-id", "00000000-0000-0000-0000-000000000001", "Player1");
        first.bindings.put(Store.bindingKey(binding), binding);
        first.saveBindings();

        Store reopened = new Store(dir);
        assertEquals("test-server", reopened.config.server.id);
        assertEquals("!", reopened.config.commands.prefix);
        assertEquals("online", reopened.config.commands.builtin.list.name);
        assertEquals(first.config.server.web.adminToken, reopened.config.server.web.adminToken);
        assertEquals("Player1", reopened.bindings.get(Store.bindingKey(binding)).gameName());
    }

    @Test void messageCleaningBoundsAndStripsControl() {
        assertEquals("A B", Bridge.clean("A\nB", 20));
        assertEquals("ABC", Bridge.clean("ABCD", 3));
        assertEquals("", Bridge.clean(null, 10));
    }

    @Test void migratesSingleBotAccountWithoutLosingBindings() throws Exception {
        String oldJson = """
                {
                  "adminToken": "admin-secret",
                  "peerSecret": "peer-secret",
                  "qq": {
                    "mode": "official",
                    "appId": "123",
                    "appSecret": "qq-secret",
                    "groups": ["group-openid"]
                  }
                }
                """;
        Files.writeString(dir.resolve("config.json"), oldJson);
        Store store = new Store(dir);
        assertNotNull(store.config.bot);
        assertEquals("official", store.config.bot.id);
        assertEquals("qq-secret", store.config.bot.official.appSecret);
        assertTrue(store.config.bot.enabled);
        assertEquals("group-openid", store.config.bot.groups.getFirst().id);
        assertTrue(Files.exists(dir.resolve("config.json")));
        assertTrue(Files.exists(dir.resolve("config.yml")));
        assertFalse(Files.exists(dir.resolve("config.json5")));
        assertNotNull(new Store(dir).config.bot);
    }

    @Test void migratesJson5CommentsSingleQuotesAndTrailingCommasToYaml() throws Exception {
        String source = """
            { // 注释
              serverId: 'json5-server',
              adminToken: 'token',
              botProfiles: [
                {id: 'example', mode: 'official', enabled: false, groups: ['group-1',],},
              ],
            }
            """;
        Files.writeString(dir.resolve("config.json5"), source);
        Store store = new Store(dir);
        assertEquals("json5-server", store.config.server.id);
        assertEquals("group-1", store.config.bot.groups.getFirst().id);
        assertTrue(Files.exists(dir.resolve("config.json5")));
        assertTrue(Files.exists(dir.resolve("config.yml")));
        store.saveConfig();
        assertEquals("json5-server", new Store(dir).config.server.id);
    }

    @Test void singleAccountSettingsPreserveSecretsAndRouteToOneBot() throws Exception {
        Store store = new Store(dir);
        Config.Bot official = new Config.Bot();
        official.id = "a"; official.mode = "official";
        official.official.appSecret = "old-secret";
        store.config.bot = official;
        Config submitted = Store.JSON.fromJson(Store.JSON.toJson(store.config), Config.class);
        submitted.bot.official.appSecret = "";
        WebPanel.preserveBotSecrets(store.config, submitted);
        assertEquals("old-secret", submitted.bot.official.appSecret);
        assertTrue(WebPanel.validBotForWeb(submitted.bot));

        Bridge bridge = new Bridge(store, null, null);
        AtomicInteger a = new AtomicInteger();
        bridge.bots = Map.of("a", event -> a.incrementAndGet());
        bridge.game("Player1", "hello");
        assertEquals(1, a.get());
    }

    @Test void groupEnrollmentIsSingleUseAndPersistsForOfficialOpenId() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true;
        bot.id = "bot1";
        bot.groups.clear();
        GroupLink links = new GroupLink(store);
        String code = links.issue(bot.id);
        assertEquals(GroupLink.Result.IGNORED, links.claim("other", "group-openid", "123456", code));
        assertEquals(GroupLink.Result.IGNORED, links.claim(bot.id, "group-openid", "123456", "bad-code"));
        assertTrue(bot.groups.isEmpty());
        assertEquals(GroupLink.Result.LINKED, links.claim(bot.id, "group-openid", "123456", code));
        assertEquals(GroupLink.Result.IGNORED, links.claim(bot.id, "another-group", "567890", code));
        assertEquals(java.util.List.of("group-openid"), bot.groupIds());
        assertEquals("", bot.groups.getFirst().name);
        assertEquals("123456", bot.groups.getFirst().qqNumber);
        assertEquals(java.util.List.of("group-openid"), new Store(dir).config.bot.groupIds());
    }

    @Test void latestGroupEnrollmentCodeReplacesPreviousAndCanBeCancelled() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true;
        GroupLink links = new GroupLink(store);
        String old = links.issue(bot.id);
        String current = links.issue(bot.id);
        assertEquals(GroupLink.Result.IGNORED, links.claim(bot.id, "123456", "123456", old));
        links.cancel();
        assertEquals(GroupLink.Result.IGNORED, links.claim(bot.id, "123456", "123456", current));
        assertTrue(bot.groups.isEmpty());
    }

    @Test void unknownGroupCanEnrollThroughNormalMessageEntryPoint() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true;
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.groupLink = new GroupLink(store);
        mod.bridge = new Bridge(store, null, mod);
        AtomicReference<String> reply = new AtomicReference<>();
        mod.bridge.bots = Map.of(bot.id, new QqAdapter() {
            @Override public void sendGame(Bridge.Event event) { }
            @Override public void reply(String group, String message, String replyId) { reply.set(message); }
        });
        String code = mod.groupLink.issue(bot.id);
        mod.handleQq(bot.id, "new-group-openid", "member-openid", "成员", "/绑定群 123456 " + code,
                "message-id", true, false);
        assertEquals(java.util.List.of("new-group-openid"), bot.groupIds());
        assertTrue(reply.get().contains("已绑定此群"));
        assertEquals(java.util.List.of("new-group-openid"), new Store(dir).config.bot.groupIds());
    }

    @Test void adminEnrollmentRequiresConfiguredGroupAndSavesSenderId() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.enabled = true;
        bot.groups.add(new Config.Group("configured-group", "", ""));
        store.saveConfig();
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.adminLink = new AdminLink(store);
        mod.bridge = new Bridge(store, null, mod);
        String code = mod.adminLink.issue(bot.id);
        mod.handleQq(bot.id, "unknown-group", "member-openid", "成员", "/绑定群管理 12345678 " + code,
                "message-id", true, false);
        assertTrue(store.config.commands.admins.isEmpty());
        mod.handleQq(bot.id, "configured-group", "member-openid", "成员", "/绑定群管理 12345678 " + code,
                "message-id", true, false);
        assertEquals(1, store.config.commands.admins.size());
        assertEquals("member-openid", store.config.commands.admins.getFirst().id);
        assertEquals("12345678", store.config.commands.admins.getFirst().qqNumber);
        assertEquals("member-openid", new Store(dir).config.commands.admins.getFirst().id);
        assertEquals(AdminLink.Result.IGNORED, mod.adminLink.claim(bot.id, "configured-group", "other", "12345678", code));
    }

    @Test void reloadReadsValidYamlAndKeepsRunningConfigOnError() throws Exception {
        Store store = new Store(dir);
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.groupLink = new GroupLink(store);
        mod.adminLink = new AdminLink(store);
        mod.bridge = new Bridge(store, null, mod);
        Config edited = ConfigFile.parse(Files.readString(dir.resolve("config.yml")));
        edited.server.name = "Reloaded Server";
        Files.writeString(dir.resolve("config.yml"), ConfigFile.render(edited));
        mod.reloadConfig();
        assertEquals("Reloaded Server", store.config.server.name);
        Files.writeString(dir.resolve("config.yml"), "server: [bad");
        assertThrows(java.io.IOException.class, mod::reloadConfig);
        assertEquals("Reloaded Server", store.config.server.name);
        edited.server.web.port++;
        Files.writeString(dir.resolve("config.yml"), ConfigFile.render(edited));
        assertThrows(java.io.IOException.class, mod::reloadConfig);
        assertEquals("Reloaded Server", store.config.server.name);
    }

    @Test void relayLabelsUseGroupRemarkAndServerName() throws Exception {
        Store store = new Store(dir);
        Config.Bot bot = store.config.bot;
        bot.groups.add(new Config.Group("group-openid", "123456", "空岛群"));
        store.config.server.name = "浮空岛生存";
        assertEquals("空岛群", Bridge.groupLabel(store.config, bot.id, "group-openid"));
        assertEquals("QQ", Bridge.groupLabel(store.config, bot.id, "other-group"));
        Bridge bridge = new Bridge(store, null, null);
        AtomicReference<Bridge.Event> sent = new AtomicReference<>();
        bridge.bots = Map.of(bot.id, sent::set);
        bridge.game("Player1", "hello");
        assertEquals("浮空岛生存", sent.get().label());
        assertEquals("浮空岛生存", Bridge.displayLabel(sent.get()));
        Bridge.Event qq = new Bridge.Event("id", "server-1", "qq", "group-openid", "空岛群", "member", "hi", 0);
        assertEquals("空岛群", Bridge.displayLabel(qq));
        assertEquals("QQ", Bridge.displayLabel(new Bridge.Event("old", "server-1", "qq", "group-openid", null, "member", "hi", 0)));
        store.saveConfig();
        assertEquals("空岛群", new Store(dir).config.bot.groups.getFirst().name);
    }

    @Test void officialPanelDescriptionsFitPlatformDisplayWidth() {
        Config config = Config.withExamples();
        config.whitelist.enabled = true;
        for (JsonElement element : OfficialCommandPanel.items(config)) {
            String description = element.getAsJsonObject().get("desc").getAsString();
            int width = description.codePoints().map(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN ? 2 : 1).sum();
            assertTrue(width <= 30, description);
        }
    }
}
