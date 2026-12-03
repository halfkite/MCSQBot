package cn.mcsqbot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Structured configuration model (schema v2) for a single Minecraft server instance. */
public final class Config {
    public static final int CURRENT_VERSION = 2;
    private static final Pattern DURATION = Pattern.compile("^(\\d+)\\s*(ms|s|m|h|d)$", Pattern.CASE_INSENSITIVE);

    public int configVersion = CURRENT_VERSION;
    public Server server = new Server();
    public Bot bot;
    public Relay relay = new Relay();
    public Commands commands = new Commands();
    public Whitelist whitelist = new Whitelist();
    public Keywords keywords = new Keywords();

    public static Config withExamples() {
        Config config = new Config();
        Bot official = new Bot();
        official.id = "bot1";
        official.name = "官方 QQ 机器人示例";
        official.mode = "official";
        official.enabled = false;
        config.bot = official;
        return config;
    }

    public static long durationMillis(String value) {
        if (value == null) throw new IllegalArgumentException("时间间隔不能为空");
        Matcher matcher = DURATION.matcher(value.strip().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) throw new IllegalArgumentException("时间间隔格式应为 3000ms、5s、2m 等");
        long amount = Long.parseLong(matcher.group(1));
        long multiplier = switch (matcher.group(2)) {
            case "ms" -> 1;
            case "s" -> 1_000;
            case "m" -> 60_000;
            case "h" -> 3_600_000;
            case "d" -> 86_400_000;
            default -> throw new IllegalArgumentException("未知的时间单位");
        };
        return Math.multiplyExact(amount, multiplier);
    }

    static boolean validCommands(Commands commands) {
        if (commands == null || commands.prefix == null || commands.prefix.isBlank()
                || commands.prefix.length() > 4 || commands.prefix.codePoints().anyMatch(Character::isWhitespace)
                || commands.admins == null
                || commands.admins.stream().anyMatch(a -> a == null || a.id == null || a.id.isBlank())
                || commands.builtin == null
                || commands.builtin.help == null || commands.builtin.help.name == null
                || commands.builtin.list == null || commands.builtin.list.name == null
                || commands.builtin.unbind == null || commands.builtin.unbind.name == null
                || commands.builtin.queryBindings == null || commands.builtin.queryBindings.name == null
                || commands.execution == null
                || !commands.builtin.list.name.matches("[\\p{L}\\p{N}_-]{1,14}")
                || !commands.builtin.help.name.matches("[\\p{L}\\p{N}_-]{1,14}")
                || !commands.builtin.unbind.name.matches("[\\p{L}\\p{N}_-]{1,14}")
                || !commands.builtin.queryBindings.name.matches("[\\p{L}\\p{N}_-]{1,14}")
                || (commands.registerOfficial && !"/".equals(commands.prefix))) return false;
        Set<String> names = new HashSet<>();
        for (String name : List.of(commands.builtin.list.name, commands.builtin.help.name,
                commands.builtin.unbind.name, commands.builtin.queryBindings.name))
            if (!names.add(name.toLowerCase(Locale.ROOT))) return false;
        Set<String> reserved = Set.of("白名单绑定", "白名单解绑", "白名单查询",
                "绑定群", "绑定群管理", "关键词列表", "关键词添加", "关键词删除",
                "指令", "指令执行", "指令预设添加", "指令预设删除", "指令预设列表");
        if (reserved.contains(commands.builtin.list.name) || reserved.contains(commands.builtin.help.name)
                || (reserved.contains(commands.builtin.queryBindings.name)
                        && !"白名单查询".equals(commands.builtin.queryBindings.name))) return false;
        if (Set.of("白名单绑定", "白名单查询", "绑定群", "绑定群管理",
                "关键词列表", "关键词添加", "关键词删除").contains(commands.builtin.unbind.name)) return false;
        if (commands.registerOfficial) {
            for (String name : List.of(commands.builtin.list.name, commands.builtin.help.name,
                    commands.builtin.unbind.name, commands.builtin.queryBindings.name)) {
                int width = name.codePoints()
                        .map(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN ? 2 : 1).sum();
                if (width > 14) return false;
            }
        }
        return true;
    }

    public void normalizeDefaults() {
        configVersion = CURRENT_VERSION;
        if (server == null) server = new Server();
        if (server.id == null) server.id = "server-1";
        if (server.name == null) server.name = "Minecraft";
        if (server.web == null) server.web = new Web();
        if (server.web.host == null) server.web.host = "127.0.0.1";
        if (server.web.adminToken == null) server.web.adminToken = "";
        if (server.cluster == null) server.cluster = new Cluster();
        if (server.cluster.secret == null) server.cluster.secret = "";
        if (server.cluster.peers == null) server.cluster.peers = new ArrayList<>();
        server.cluster.peers.removeIf(java.util.Objects::isNull);
        for (Peer peer : server.cluster.peers) {
            if (peer.id == null) peer.id = "";
            if (peer.url == null) peer.url = "";
        }

        if (bot != null) {
            if (bot.id == null) bot.id = "";
            if (bot.name == null) bot.name = "";
            if ("qq".equalsIgnoreCase(bot.mode)) bot.mode = "onebot";
            if (bot.mode == null || bot.mode.isBlank()) bot.mode = "official";
            if (bot.connectDelay == null || bot.connectDelay.isBlank()) bot.connectDelay = "3000ms";
            if (bot.groups == null) bot.groups = new ArrayList<>();
            bot.groups.removeIf(java.util.Objects::isNull);
            for (Group group : bot.groups) {
                if (group.id == null) group.id = "";
                if (group.qqNumber == null) group.qqNumber = "";
                if (group.name == null) group.name = "";
            }
            if (bot.official == null) bot.official = new Official();
            if (bot.official.appId == null) bot.official.appId = "";
            if (bot.official.appSecret == null) bot.official.appSecret = "";
            if (bot.official.reconnectInterval == null || bot.official.reconnectInterval.isBlank())
                bot.official.reconnectInterval = "5s";
            if (bot.onebot == null) bot.onebot = new OneBot();
            if (bot.onebot.apiUrl == null) bot.onebot.apiUrl = "http://127.0.0.1:3000";
            if (bot.onebot.accessToken == null) bot.onebot.accessToken = "";
            if (bot.onebot.eventSecret == null) bot.onebot.eventSecret = "";
            if (bot.onebot.healthCheckInterval == null || bot.onebot.healthCheckInterval.isBlank())
                bot.onebot.healthCheckInterval = "5s";
        }

        if (relay == null) relay = new Relay();
        if (relay.chat == null) relay.chat = new Chat();
        if (relay.events == null) relay.events = new Events();
        if (relay.players == null) relay.players = new Players();
        if (relay.players.fakeDetection == null) relay.players.fakeDetection = "auto";
        if (relay.players.fakePrefix == null) relay.players.fakePrefix = "bot_";
        if (relay.filters == null) relay.filters = new Filters();
        if (relay.filters.ignorePatterns == null) relay.filters.ignorePatterns = new ArrayList<>();
        if (relay.filters.deathIgnorePatterns == null) relay.filters.deathIgnorePatterns = new ArrayList<>();

        if (commands == null) commands = new Commands();
        if (commands.prefix == null) commands.prefix = "/";
        if (commands.admins == null) commands.admins = new ArrayList<>();
        commands.admins.removeIf(java.util.Objects::isNull);
        for (Admin admin : commands.admins) {
            if (admin.id == null) admin.id = "";
            if (admin.qqNumber == null) admin.qqNumber = "";
        }
        if (commands.builtin == null) commands.builtin = new BuiltinCommands();
        if (commands.builtin.help == null) commands.builtin.help = new CommandToggle(true, "help");
        if (commands.builtin.list == null) commands.builtin.list = new CommandToggle(true, "list");
        if (commands.builtin.unbind == null) commands.builtin.unbind = new CommandToggle(true, "白名单解绑");
        if (commands.builtin.queryBindings == null) commands.builtin.queryBindings = new CommandToggle(true, "白名单查询");
        if ("解绑白名单".equals(commands.builtin.unbind.name)) commands.builtin.unbind.name = "白名单解绑";
        if ("我的白名单".equals(commands.builtin.queryBindings.name)) commands.builtin.queryBindings.name = "白名单查询";
        if (commands.execution == null) commands.execution = new CommandExecution();

        if (whitelist == null) whitelist = new Whitelist();
        if (keywords == null) keywords = new Keywords();
        if (keywords.rules == null) keywords.rules = new ArrayList<>();
    }

    public static final class Server {
        public String id = "server-1";
        public String name = "Minecraft";
        public Web web = new Web();
        public Cluster cluster = new Cluster();
    }

    public static final class Web {
        public String host = "127.0.0.1";
        public int port = 8777;
        public String adminToken = "";
    }

    public static final class Cluster {
        public String secret = "";
        public List<Peer> peers = new ArrayList<>();
    }

    public static final class Peer {
        public String id = "";
        public String url = "";
    }

    public static final class Bot {
        public String id = "";
        public String name = "";
        /** official or onebot (written as official or onebot in YAML; qq accepted as alias). */
        public String mode = "official";
        public boolean enabled = false;
        /** Delay before the first connection, for example 3000ms or 5s. */
        public String connectDelay = "3000ms";
        public List<Group> groups = new ArrayList<>();
        public Official official = new Official();
        public OneBot onebot = new OneBot();

        public boolean hasGroup(String groupId) {
            return findGroup(groupId) != null;
        }

        public Group findGroup(String groupId) {
            if (groupId == null || groups == null) return null;
            for (Group group : groups) {
                if (group != null && groupId.equals(group.id)) return group;
            }
            return null;
        }

        public List<String> groupIds() {
            if (groups == null) return List.of();
            List<String> ids = new ArrayList<>(groups.size());
            for (Group group : groups) {
                if (group != null && group.id != null && !group.id.isBlank()) ids.add(group.id);
            }
            return ids;
        }
    }

    public static final class Group {
        public String id = "";
        public String qqNumber = "";
        public String name = "";

        public Group() { }

        public Group(String id, String qqNumber, String name) {
            this.id = id == null ? "" : id;
            this.qqNumber = qqNumber == null ? "" : qqNumber;
            this.name = name == null ? "" : name;
        }
    }

    public static final class Official {
        public String appId = "";
        public String appSecret = "";
        /** Delay between Gateway reconnect attempts, for example 5s. */
        public String reconnectInterval = "5s";
    }

    public static final class OneBot {
        public String apiUrl = "http://127.0.0.1:3000";
        public String accessToken = "";
        public String eventSecret = "";
        /** OneBot HTTP availability check interval, for example 5s. */
        public String healthCheckInterval = "5s";
    }

    public static final class Relay {
        public Chat chat = new Chat();
        public Events events = new Events();
        public Players players = new Players();
        public Filters filters = new Filters();
    }

    public static final class Chat {
        public boolean gameToQq = true;
        public boolean qqToGame = true;
        public boolean requireBinding = false;
    }

    public static final class Events {
        public boolean achievements = true;
        public boolean deaths = true;
        public boolean playerJoin = true;
        public boolean playerLeave = true;
        public boolean fakePlayerJoin = false;
        public boolean fakePlayerLeave = false;
        public boolean serverStart = true;
        public boolean serverStop = true;
        public boolean botDisconnect = false;
    }

    public static final class Players {
        public int joinCooldownSeconds = 30;
        public int leaveDelaySeconds = 3;
        public String fakeDetection = "auto";
        public String fakePrefix = "bot_";
    }

    public static final class Filters {
        public List<String> ignorePatterns = new ArrayList<>(List.of("^!!.*", "^！s$"));
        public List<String> deathIgnorePatterns = new ArrayList<>();
    }

    public static final class Commands {
        public String prefix = "/";
        public boolean registerOfficial = false;
        public boolean requireMention = false;
        public boolean adminOnly = false;
        public List<Admin> admins = new ArrayList<>();
        public BuiltinCommands builtin = new BuiltinCommands();
        public CommandExecution execution = new CommandExecution();

        public boolean isAdmin(String memberId) {
            if (memberId == null || admins == null) return false;
            for (Admin admin : admins) {
                if (admin != null && memberId.equals(admin.id)) return true;
            }
            return false;
        }
    }

    public static final class Admin {
        public String id = "";
        public String qqNumber = "";

        public Admin() { }

        public Admin(String id, String qqNumber) {
            this.id = id == null ? "" : id;
            this.qqNumber = qqNumber == null ? "" : qqNumber;
        }
    }

    public static final class CommandToggle {
        public boolean enabled = true;
        public String name = "";

        public CommandToggle() { }

        public CommandToggle(boolean enabled, String name) {
            this.enabled = enabled;
            this.name = name == null ? "" : name;
        }
    }

    public static final class BuiltinCommands {
        public CommandToggle help = new CommandToggle(true, "help");
        public CommandToggle list = new CommandToggle(true, "list");
        public CommandToggle unbind = new CommandToggle(true, "白名单解绑");
        public CommandToggle queryBindings = new CommandToggle(true, "白名单查询");
    }

    public static final class CommandExecution {
        public boolean enabled = false;
        public boolean adminOnly = true;
        public boolean presetsEnabled = false;
        public boolean allowDirect = false;
    }

    public static final class Whitelist {
        public boolean enabled = false;
        public boolean syncVanilla = true;
        public boolean unbindOnGroupLeave = false;
        public int maxBindingsPerQq = 1;
    }

    public static final class Keywords {
        public boolean enabled = false;
        public List<KeywordRule> rules = new ArrayList<>();
    }

    public static final class KeywordRule {
        public String keyword = "";
        public String reply = "";
        /** contains, exact, or regex. */
        public String match = "contains";
    }
}
