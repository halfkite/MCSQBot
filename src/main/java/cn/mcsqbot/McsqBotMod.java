package cn.mcsqbot;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class McsqBotMod implements ModInitializer {
    static final Logger LOGGER = LoggerFactory.getLogger("mcsqbot");
    volatile GroupLink groupLink;
    volatile AdminLink adminLink;
    private final ScheduledExecutorService botStarter = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "mcsqbot-bot-starter"); thread.setDaemon(true); return thread;
    });
    private final Map<String, ScheduledFuture<?>> pendingBotStarts = new ConcurrentHashMap<>();
    private final Map<String, Long> lastPlayerLeaves = new ConcurrentHashMap<>();
    private final Map<String, Long> pendingLeaveNoticeIds = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> pendingLeaveNotices = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong leaveNoticeSequence = new java.util.concurrent.atomic.AtomicLong();
    private long botStartGeneration;
    private ReloadWait reloadWait;
    private boolean disconnectedSinceReady;
    private boolean startupNoticePending;
    record ReloadWait(CommandSourceStack source, long generation, String provider) { }
    Store store;
    Bridge bridge;
    WebPanel panel;
    MinecraftServer minecraft;
    OnlineTimeTracker onlineTime;
    java.util.function.Function<String, java.util.Optional<net.minecraft.server.players.NameAndId>> gameIdResolver;

    @Override public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(this::started);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stop());
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            if (bridge == null) return;
            String content = message.decoratedContent().getString();
            if (store.config.keywords.enabled) {
                String keywordReply = KeywordReplies.reply(store.keywords.data.rules, content);
                if (keywordReply != null)
                    minecraft.getPlayerList().broadcastSystemMessage(
                            Component.literal("[关键词] " + keywordReply), false);
            }
            String uuid = sender.getUUID().toString();
            if (store.config.relay.chat.requireBinding
                    && store.bindings.values().stream().noneMatch(b -> b.uuid().equals(uuid))) return;
            bridge.game(sender.getName().getString(), content);
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> playerJoined(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> playerLeft(handler.player));
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (bridge == null || !store.config.relay.events.deaths || !(entity instanceof ServerPlayer player)) return;
            String deathMessage = source.getLocalizedDeathMessage(player).getString();
            if (!ignoredDeath(store.config, deathMessage))
                bridge.notice(player.getName().getString(), deathMessage);
        });
        ServerMessageEvents.GAME_MESSAGE.register((server, message, overlay) -> {
            if (bridge == null || !store.config.relay.events.achievements
                    || !(message.getContents() instanceof TranslatableContents translated)
                    || !translated.getKey().startsWith("chat.type.advancement.")) return;
            bridge.notice("成就", message.getString());
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
                Commands.literal("mcsqbot").executes(ctx -> showHelp(ctx.getSource()))
                    .then(Commands.literal("help").executes(ctx -> showHelp(ctx.getSource())))
                    .then(Commands.literal("status").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal("MCSQBot: " + store.config.server.name + ", 机器人账号: " + bridge.bots.size()), false);
                        return 1;
                    }))
                    .then(Commands.literal("reload").requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
                        .executes(ctx -> {
                            try {
                                reloadConfig(ctx.getSource());
                                return 1;
                            } catch (IOException e) {
                                LOGGER.warn("MCSQBot config reload failed: {}", e.getMessage());
                                ctx.getSource().sendFailure(Component.literal("MCSQBot 重载失败：" + e.getMessage()));
                                return 0;
                            }
                        }))
                    .then(Commands.literal("group").requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
                        .then(Commands.literal("bind").executes(ctx -> {
                            if (store == null || groupLink == null || store.config.bot == null || !store.config.bot.enabled) {
                                ctx.getSource().sendFailure(Component.literal("请先启用本服务端的 QQ 机器人"));
                                return 0;
                            }
                            String provider = store.config.bot.id;
                            String code = groupLink.issue(provider);
                            String command = store.config.commands.prefix + "绑定群 <群QQ号> " + code;
                            consoleKey("群绑定口令：在目标 QQ 群发送 " + command + "；官方机器人请 @机器人。5 分钟内有效，仅可使用一次。");
                            ctx.getSource().sendSuccess(() -> Component.literal("群绑定口令已输出到服务端控制台"), false);
                            return 1;
                        }))
                        .then(Commands.literal("cancel").executes(ctx -> {
                            if (groupLink != null) groupLink.cancel();
                            ctx.getSource().sendSuccess(() -> Component.literal("已取消待处理的 QQ 群绑定口令"), false);
                            return 1;
                        })))
                    .then(Commands.literal("admin").requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
                        .then(Commands.literal("bind").executes(ctx -> {
                            if (store == null || adminLink == null || store.config.bot == null
                                    || !store.config.bot.enabled || store.config.bot.groups.isEmpty()) {
                                ctx.getSource().sendFailure(Component.literal("请先启用 QQ 机器人并绑定至少一个群"));
                                return 0;
                            }
                            String provider = store.config.bot.id;
                            String command = store.config.commands.prefix + "绑定群管理 <QQ号> " + adminLink.issue(provider);
                            consoleKey("管理员账号绑定口令：在已绑定的 QQ 群由目标账号发送 " + command
                                    + "；官方机器人请 @机器人。5 分钟内有效，仅可使用一次。");
                            ctx.getSource().sendSuccess(() -> Component.literal("管理员账号绑定口令已输出到服务端控制台"), false);
                            return 1;
                        }))
                        .then(Commands.literal("cancel").executes(ctx -> {
                            if (adminLink != null) adminLink.cancel();
                            ctx.getSource().sendSuccess(() -> Component.literal("已取消待处理的管理员账号绑定口令"), false);
                            return 1;
                        })))
        ));
    }

    private static void consoleKey(String line) {
        LOGGER.info("{}", line);
    }

    private int showHelp(CommandSourceStack source) {
        if (store == null) { source.sendFailure(Component.literal("MCSQBot 尚未启动")); return 0; }
        source.sendSuccess(() -> Component.literal("MCSQBot 指令：/mcsqbot help、/mcsqbot status"), false);
        source.sendSuccess(() -> Component.literal("管理员：/mcsqbot reload、/mcsqbot group bind|cancel、/mcsqbot admin bind|cancel"), false);
        source.sendSuccess(() -> Component.literal("白名单：在已绑定 QQ 群发送 "
                + store.config.commands.prefix + "白名单绑定 <QQ号> <游戏ID>；解绑用 "
                + store.config.commands.prefix + store.config.commands.builtin.unbind.name + "，查询用 "
                + store.config.commands.prefix + store.config.commands.builtin.queryBindings.name), false);
        source.sendSuccess(() -> Component.literal("关键词：群内发送 " + store.config.commands.prefix
                + "关键词列表；总开关在 config.yml 的 keywords.enabled，规则和群内权限在 keywords.yml"), false);
        source.sendSuccess(() -> Component.literal("群内指令执行：" + store.config.commands.prefix
                + "指令预设添加 <名称> <具体指令>；需开启 commands.execution.enabled 和 commands.execution.presetsEnabled"), false);
        return 1;
    }

    private void playerJoined(ServerPlayer player) {
        if (bridge == null || store == null) return;
        String uuid = player.getUUID().toString();
        if (onlineTime != null) onlineTime.joined(uuid);
        cancelPendingLeaveNotice(uuid);
        boolean fake = isFakePlayer(player);
        long now = System.currentTimeMillis();
        Long lastLeave = lastPlayerLeaves.remove(uuid);
        if (!fake && lastLeave != null && now - lastLeave <= store.config.relay.players.joinCooldownSeconds * 1000L) return;
        if (fake) {
            if (store.config.relay.events.fakePlayerJoin) bridge.notice(player.getName().getString(), "假人加入了游戏");
        } else if (store.config.relay.events.playerJoin) {
            bridge.notice(player.getName().getString(), "加入了游戏");
        }
    }

    private void playerLeft(ServerPlayer player) {
        if (bridge == null || store == null) return;
        String uuid = player.getUUID().toString();
        if (onlineTime != null) {
            try { onlineTime.left(uuid); }
            catch (IOException e) { LOGGER.warn("Could not save online time for {}", uuid, e); }
        }
        boolean fake = isFakePlayer(player);
        String name = player.getName().getString();
        if (fake) {
            if (store.config.relay.events.fakePlayerLeave) bridge.notice(name, "假人退出了游戏");
            return;
        }
        lastPlayerLeaves.put(uuid, System.currentTimeMillis());
        if (!store.config.relay.events.playerLeave) return;
        long delay = store.config.relay.players.leaveDelaySeconds;
        if (delay <= 0) {
            bridge.notice(name, "退出了游戏");
        } else {
            cancelPendingLeaveNotice(uuid);
            long noticeId = leaveNoticeSequence.incrementAndGet();
            pendingLeaveNoticeIds.put(uuid, noticeId);
            try {
                ScheduledFuture<?> future = botStarter.schedule(() -> {
                    MinecraftServer server = minecraft;
                    if (server == null) return;
                    server.execute(() -> {
                        if (!pendingLeaveNoticeIds.remove(uuid, noticeId)) return;
                        pendingLeaveNotices.remove(uuid);
                        if (bridge != null) bridge.notice(name, "退出了游戏");
                    });
                }, delay, TimeUnit.SECONDS);
                pendingLeaveNotices.put(uuid, future);
            } catch (java.util.concurrent.RejectedExecutionException ignored) { }
        }
    }

    private void cancelPendingLeaveNotice(String uuid) {
        pendingLeaveNoticeIds.remove(uuid);
        ScheduledFuture<?> pending = pendingLeaveNotices.remove(uuid);
        if (pending != null) pending.cancel(false);
    }

    private boolean isFakePlayer(ServerPlayer player) {
        String name = player.getName().getString();
        String prefix = store.config.relay.players.fakePrefix == null ? "bot_" : store.config.relay.players.fakePrefix;
        return switch (store.config.relay.players.fakeDetection) {
            case "prefix" -> !prefix.isEmpty() && name.startsWith(prefix);
            case "unbound" -> store.bindings.values().stream().noneMatch(b -> b.uuid().equals(player.getUUID().toString()));
            default -> (!prefix.isEmpty() && name.startsWith(prefix))
                    || player.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("fake");
        };
    }

    static boolean ignoredDeath(Config config, String message) {
        if (config == null || config.relay == null || config.relay.filters == null
                || config.relay.filters.deathIgnorePatterns == null) return false;
        for (String expression : config.relay.filters.deathIgnorePatterns) {
            try {
                if (expression != null && java.util.regex.Pattern.compile(expression).matcher(message).find()) return true;
            } catch (java.util.regex.PatternSyntaxException e) {
                LOGGER.warn("Ignoring invalid death filter: {}", expression);
            }
        }
        return false;
    }

    private void started(MinecraftServer server) {
        minecraft = server;
        try {
            Path configRoot = FabricLoader.getInstance().getConfigDir();
            Path configDir = configRoot.resolve("mcsqbot");
            Store.migrateLegacyDirectoryIfNeeded(configRoot.resolve("qqht"), configDir);
            store = new Store(configDir);
            groupLink = new GroupLink(store);
            adminLink = new AdminLink(store);
            onlineTime = new OnlineTimeTracker(configDir.resolve("online-times.json"));
            bridge = new Bridge(store, server, this);
            panel = new WebPanel(this, store);
            startupNoticePending = store.config.relay.events.serverStart;
            restartQq();
            botStarter.scheduleAtFixedRate(() -> {
                try { if (onlineTime != null) onlineTime.checkpoint(); }
                catch (IOException e) { LOGGER.warn("Could not save today's online time", e); }
            }, 1, 1, TimeUnit.MINUTES);
            LOGGER.info("MCSQBot started: {} at {}:{}", store.config.server.id,
                    store.config.server.web.host, store.config.server.web.port);
        } catch (Exception e) { LOGGER.error("MCSQBot failed to start", e); }
    }

    synchronized void restartQq() {
        if (bridge == null) return;
        reloadWait = null;
        disconnectedSinceReady = false;
        if (groupLink != null) groupLink.cancel();
        if (adminLink != null) adminLink.cancel();
        long generation = ++botStartGeneration;
        pendingBotStarts.values().forEach(task -> task.cancel(false));
        pendingBotStarts.clear();
        for (QqAdapter bot : bridge.bots.values()) bot.close();
        bridge.bots = Map.of();
        Config.Bot profile = store.config.bot;
        if (profile == null || !profile.enabled) return;
        if (profile.id == null || profile.id.isBlank()) {
            LOGGER.warn("Skipping enabled bot with missing id: {}", profile.id);
            return;
        }
        long delay;
        try { delay = Config.durationMillis(profile.connectDelay); }
        catch (RuntimeException e) {
            LOGGER.warn("Invalid connectDelay for bot {}; using 3000ms", profile.id);
            delay = 3_000;
        }
        if (delay == 0) startBot(profile, generation);
        else pendingBotStarts.put(profile.id, botStarter.schedule(
                () -> startBot(profile, generation), delay, TimeUnit.MILLISECONDS));
    }

    synchronized void reloadConfig() throws IOException { reloadConfig(null); }

    synchronized void reloadConfig(CommandSourceStack source) throws IOException {
        if (store == null || bridge == null) throw new IOException("模组尚未启动");
        Config next = store.readConfig();
        Config current = store.config;
        if (!next.server.web.host.equals(current.server.web.host)
                || next.server.web.port != current.server.web.port)
            throw new IOException("server.web.host/port 已修改；请重启服务端以切换网页监听地址");
        store.config = next;
        restartQq();
        Config.Bot profile = next.bot != null && next.bot.enabled ? next.bot : null;
        if (profile == null) {
            reloadComplete(source, "MCSQBot 配置重载成功；机器人未启用");
        } else {
            reloadWait = new ReloadWait(source, botStartGeneration, profile.id);
            if (source != null) source.sendSuccess(() -> Component.literal("MCSQBot 配置已读取，正在等待机器人连接成功…"), false);
        }
    }

    synchronized void botConnected(String provider, QqAdapter adapter) {
        if (bridge == null || bridge.bots.get(provider) != adapter) return;
        LOGGER.info("MCSQBot 机器人 {} 已连接", provider);
        if (startupNoticePending) {
            startupNoticePending = false;
            adapter.notifyGroups("[" + store.config.server.name + "] 游戏服务端已启动")
                    .exceptionally(error -> { LOGGER.warn("MCSQBot 开服通知发送失败", error); return null; });
        }
        ReloadWait wait = reloadWait;
        if (wait != null && wait.generation() == botStartGeneration && wait.provider().equals(provider)) {
            reloadWait = null;
            reloadComplete(wait.source(), "MCSQBot 配置重载成功，机器人 " + provider + " 已连接");
        }
        if (disconnectedSinceReady && store.config.relay.events.botDisconnect) {
            disconnectedSinceReady = false;
            adapter.sendGame(new Bridge.Event(UUID.randomUUID().toString(), store.config.server.id, "game", "",
                    store.config.server.name, "连接", "机器人连接曾中断，现已恢复", 0));
        }
    }

    synchronized void botDisconnected(String provider, QqAdapter adapter) {
        if (bridge != null && bridge.bots.get(provider) == adapter) {
            disconnectedSinceReady = true;
            LOGGER.warn("MCSQBot 机器人 {} 已断开，等待重连", provider);
        }
    }

    private void reloadComplete(CommandSourceStack source, String message) {
        LOGGER.info("{}", message);
        if (source != null) {
            Runnable notify = () -> source.sendSuccess(() -> Component.literal(message), false);
            if (minecraft != null) minecraft.execute(notify); else notify.run();
        }
    }

    private synchronized void startBot(Config.Bot profile, long generation) {
        if (generation != botStartGeneration || bridge == null || profile == null || !profile.enabled) return;
        pendingBotStarts.remove(profile.id);
        QqAdapter bot = QqAdapter.create(store, this, profile);
        if (bot == null) return;
        Map<String, QqAdapter> next = new java.util.LinkedHashMap<>(bridge.bots);
        next.put(profile.id, bot);
        bridge.bots = Map.copyOf(next);
    }

    Config.Bot profile(String id) {
        if (store == null || store.config.bot == null || id == null) return null;
        return id.equals(store.config.bot.id) ? store.config.bot : null;
    }

    void handleQq(String provider, String group, String sender, String nickname, String message,
                  String replyId, boolean mentioned, boolean groupAdmin) {
        Config.Bot profile = profile(provider);
        if (profile == null || !profile.enabled || group == null || sender == null || sender.isBlank()
                || message == null) return;
        String text = QqMessageText.normalize(message, mentioned);
        Config.Commands commands = store.config.commands;
        String linkPrefix = commands.prefix + "绑定群 ";
        if (text.startsWith(linkPrefix)) {
            String[] parts = text.substring(linkPrefix.length()).strip().split("\\s+");
            if (parts.length != 2 || !parts[0].matches("[0-9]{5,20}")) {
                reply(provider, group, "用法：" + commands.prefix + "绑定群 <群QQ号> <密钥>", replyId);
                return;
            }
            if ("onebot".equals(profile.mode) && !parts[0].equals(group)) {
                reply(provider, group, "群QQ号与当前群不一致", replyId); return;
            }
            GroupLink.Result result = groupLink == null ? GroupLink.Result.IGNORED
                    : groupLink.claim(provider, group, parts[0], parts[1]);
            if (result == GroupLink.Result.LINKED) {
                LOGGER.info("QQ group {} enrolled for bot {}", group, provider);
                reply(provider, group, "已绑定此群，群标识已写入配置文件", replyId);
            } else if (result == GroupLink.Result.ALREADY_LINKED) reply(provider, group, "此群已在配置中，口令已失效", replyId);
            else if (result == GroupLink.Result.SAVE_FAILED) reply(provider, group, "保存群配置失败，口令仍有效，请稍后重试", replyId);
            return;
        }
        String adminPrefix = commands.prefix + "绑定群管理 ";
        if (text.startsWith(adminPrefix)) {
            String[] parts = text.substring(adminPrefix.length()).strip().split("\\s+");
            if (parts.length != 2 || !parts[0].matches("[0-9]{5,20}")) {
                reply(provider, group, "用法：" + commands.prefix + "绑定群管理 <QQ号> <密钥>", replyId);
                return;
            }
            if ("onebot".equals(profile.mode) && !parts[0].equals(sender)) {
                reply(provider, group, "QQ号与发送者不一致", replyId); return;
            }
            AdminLink.Result result = adminLink == null ? AdminLink.Result.IGNORED
                    : adminLink.claim(provider, group, sender, parts[0], parts[1]);
            if (result == AdminLink.Result.LINKED) reply(provider, group, "已将你的 QQ 成员标识加入指令管理员列表", replyId);
            else if (result == AdminLink.Result.ALREADY_LINKED) reply(provider, group, "此账号已是指令管理员，口令已失效", replyId);
            else if (result == AdminLink.Result.SAVE_FAILED) reply(provider, group, "保存管理员配置失败，口令仍有效，请检查服务端日志", replyId);
            return;
        }
        if (!profile.hasGroup(group)) return;
        if (!text.startsWith(commands.prefix)) {
            relayQqMessage(provider, group, sender, nickname, text, replyId);
            return;
        }
        String body = text.substring(commands.prefix.length()).strip();
        String command = body.split("\\s+", 2)[0];
        String argument = body.length() > command.length() ? body.substring(command.length()).strip() : "";
        if (!isKnownQqCommand(commands, command)) {
            relayQqMessage(provider, group, sender, nickname, text, replyId);
            return;
        }
        if (isKeywordCommand(command)) {
            if (commands.requireMention && !mentioned) return;
            handleKeywordCommand(provider, group, sender, text, replyId, groupAdmin);
            return;
        }
        boolean executionCommand = isCommandExecutionCommand(command);
        boolean bindCommand = "白名单绑定".equals(command);
        boolean unbindCommand = commands.builtin.unbind.enabled && commands.builtin.unbind.name.equalsIgnoreCase(command);
        boolean helpCommand = commands.builtin.help.enabled && commands.builtin.help.name.equalsIgnoreCase(command);
        boolean myBindingsCommand = commands.builtin.queryBindings.enabled
                && commands.builtin.queryBindings.name.equalsIgnoreCase(command);
        if (commands.requireMention && !mentioned) return;
        if (commands.adminOnly && !executionCommand && !bindCommand && !unbindCommand && !myBindingsCommand && !helpCommand
                && !groupAdmin && !commands.isAdmin(sender)) {
            reply(provider, group, "仅群管理员或配置的管理账号可执行此指令", replyId);
            return;
        }
        if (executionCommand) {
            String rawArgument = rawCommandArgument(message, mentioned, commands.prefix, command, argument);
            handleCommandExecution(provider, group, sender, command, rawArgument, replyId, groupAdmin);
            return;
        }
        if (helpCommand) {
            Thread.startVirtualThread(() -> {
                try {
                    byte[] png = HelpImage.render(store.config, store.keywords.data);
                    QqAdapter bot = bridge.bots.get(provider);
                    if (bot != null) bot.replyImage(group, png, replyId);
                } catch (IOException e) {
                    LOGGER.warn("Could not render QQ command help", e);
                    reply(provider, group, "帮助图片生成失败", replyId);
                }
            });
            return;
        }
        if (myBindingsCommand) {
            if (!store.config.whitelist.enabled) { reply(provider, group, "白名单绑定模块未启用", replyId); return; }
            if ("全部".equals(argument)) {
                if (!groupAdmin && !commands.isAdmin(sender)) {
                    reply(provider, group, "仅群管理员或配置的管理账号可查询全部绑定", replyId); return;
                }
                java.util.List<Store.Binding> all = store.bindings.values().stream()
                        .sorted(java.util.Comparator.comparing(Store.Binding::provider)
                                .thenComparing(Store.Binding::qqId).thenComparing(Store.Binding::gameName)).toList();
                Thread.startVirtualThread(() -> {
                    try {
                        QqAdapter bot = bridge.bots.get(provider);
                        if (bot != null) for (byte[] png : BindingTableImage.renderPages(store.config.server.name, all))
                            bot.replyImage(group, png, replyId);
                    } catch (IOException e) { LOGGER.warn("白名单表格生成失败", e); reply(provider, group, "表格生成失败", replyId); }
                });
            } else if (argument.isBlank()) {
                java.util.List<String> names = store.bindings.values().stream()
                        .filter(binding -> binding.provider().equals(provider) && binding.qqId().equals(sender))
                        .map(binding -> "QQ号 " + (binding.qqNumber().isBlank() ? "未记录" : binding.qqNumber())
                                + " · 游戏ID " + binding.gameName() + " · UUID " + binding.uuid())
                        .sorted().toList();
                reply(provider, group, names.isEmpty() ? "你尚未绑定游戏账号"
                        : "你的白名单绑定：\n" + String.join("\n", names), replyId);
            } else reply(provider, group, "用法：" + commands.prefix + commands.builtin.queryBindings.name + " [全部]", replyId);
            return;
        }
        if (bindCommand) {
            if (!store.config.whitelist.enabled) { reply(provider, group, "白名单绑定模块未启用", replyId); return; }
            String[] parts = argument.split("\\s+");
            if (parts.length != 2 || !parts[0].matches("[0-9]{5,20}")
                    || !parts[1].matches("[A-Za-z0-9_]{3,16}")) {
                reply(provider, group, "用法：" + commands.prefix + "白名单绑定 <QQ号> <游戏ID>（空格分隔）", replyId);
                return;
            }
            Thread.startVirtualThread(() -> {
                try {
                    net.minecraft.server.players.NameAndId player = (gameIdResolver == null
                            ? minecraft.services().nameToIdCache().get(parts[1]) : gameIdResolver.apply(parts[1]))
                            .orElseThrow(() -> new IllegalArgumentException("游戏ID不存在或无法解析"));
                    bind(new Store.Binding(provider, sender, player.id().toString(), player.name(), parts[0]));
                    reply(provider, group, "已绑定 " + parts[0] + " → " + player.name()
                            + (store.config.whitelist.syncVanilla ? "；已同步原版白名单" : "；原版白名单同步已关闭"), replyId);
                } catch (BindingRejectedException e) {
                    reply(provider, group, e.getMessage(), replyId);
                } catch (Exception e) { reply(provider, group, "绑定失败：" + e.getMessage(), replyId); }
            });
            return;
        }
        if (unbindCommand) {
            if (!store.config.whitelist.enabled) { reply(provider, group, "白名单绑定模块未启用", replyId); return; }
            if (!argument.matches("[A-Za-z0-9_]{3,16}")) {
                reply(provider, group, "用法：" + commands.prefix + commands.builtin.unbind.name + " <游戏ID>", replyId); return;
            }
            Store.Binding target = store.bindings.values().stream()
                    .filter(binding -> binding.provider().equals(provider) && binding.gameName().equalsIgnoreCase(argument))
                    .findFirst().orElse(null);
            if (target == null) { reply(provider, group, "未找到此游戏ID的白名单绑定", replyId); return; }
            if (!target.qqId().equals(sender) && !groupAdmin && !commands.isAdmin(sender)) {
                reply(provider, group, "非管理员只能解绑自己的白名单", replyId); return;
            }
            try {
                applyBinding(target, true, true);
                reply(provider, group, "已解绑 " + target.gameName(), replyId);
            } catch (IOException e) { reply(provider, group, "解绑失败", replyId); }
            return;
        }
        if (!commands.builtin.list.enabled) { reply(provider, group, "在线玩家查询已关闭", replyId); return; }
        minecraft.execute(() -> {
            java.util.List<OnlineListImage.Player> players = minecraft.getPlayerList().getPlayers().stream()
                    .map(player -> new OnlineListImage.Player(player.getName().getString(), isFakePlayer(player),
                            onlineTime == null ? 0 : onlineTime.todayMillis(player.getUUID().toString()))).toList();
            String serverName = store.config.server.name;
            OnlineListImage.Stats stats = OnlineListImage.Stats.from(
                    minecraft.getAverageTickTimeNanos(), minecraft.tickRateManager().tickrate());
            Thread.startVirtualThread(() -> {
                try {
                    for (byte[] png : OnlineListImage.renderPages(serverName, players, stats)) {
                        QqAdapter bot = bridge.bots.get(provider);
                        if (bot != null) bot.replyImage(group, png, replyId);
                    }
                } catch (IOException e) {
                    LOGGER.warn("Could not render online list", e);
                    reply(provider, group, "在线玩家图片生成失败", replyId);
                }
            });
        });
    }

    private static boolean isKeywordCommand(String command) {
        return "关键词列表".equals(command) || "关键词添加".equals(command) || "关键词删除".equals(command);
    }

    private static boolean isCommandExecutionCommand(String command) {
        return "指令".equals(command) || "指令执行".equals(command)
                || "指令预设添加".equals(command) || "指令预设删除".equals(command)
                || "指令预设列表".equals(command);
    }

    private static String rawCommandArgument(String message, boolean mentioned, String prefix,
                                             String expectedCommand, String fallback) {
        String text = QqMessageText.commandText(message, mentioned);
        if (!text.startsWith(prefix)) return fallback;
        String body = text.substring(prefix.length()).strip();
        String[] parts = body.split("\\s+", 2);
        return parts.length == 2 && expectedCommand.equals(parts[0]) ? parts[1].strip() : fallback;
    }

    static boolean isKnownQqCommand(Config.Commands commands, String command) {
        return isKeywordCommand(command) || isCommandExecutionCommand(command) || "白名单绑定".equals(command)
                || commands.builtin.list.name.equalsIgnoreCase(command)
                || commands.builtin.help.enabled && commands.builtin.help.name.equalsIgnoreCase(command)
                || commands.builtin.unbind.enabled && commands.builtin.unbind.name.equalsIgnoreCase(command)
                || commands.builtin.queryBindings.enabled && commands.builtin.queryBindings.name.equalsIgnoreCase(command);
    }

    private void relayQqMessage(String provider, String group, String sender, String nickname,
                                String text, String replyId) {
        String keywordReply = store.config.keywords.enabled
                ? KeywordReplies.reply(store.keywords.data.rules, text) : null;
        if (keywordReply != null) reply(provider, group, keywordReply, replyId);
        bridge.qq(provider, group, sender, nickname, text);
    }

    private void reply(String provider, String group, String message, String id) {
        QqAdapter bot = bridge.bots.get(provider);
        if (bot != null) bot.reply(group, message, id);
    }

    private void handleKeywordCommand(String provider, String group, String sender, String text,
                                      String replyId, boolean groupAdmin) {
        String prefix = store.config.commands.prefix;
        KeywordStore.Data settings = store.keywords.data;
        if (text.equals(prefix + "关键词列表")) {
            if (settings.rules.isEmpty()) { reply(provider, group, "尚无关键词规则", replyId); return; }
            String list = settings.rules.stream().limit(20)
                    .map(rule -> rule.keyword + " (" + rule.match + ")")
                    .collect(java.util.stream.Collectors.joining("、"));
            reply(provider, group, "关键词：" + list + (settings.rules.size() > 20 ? "…" : ""), replyId);
            return;
        }
        boolean adding = text.startsWith(prefix + "关键词添加 ");
        boolean removing = text.startsWith(prefix + "关键词删除 ");
        if (!adding && !removing) {
            reply(provider, group, "用法：" + prefix + "关键词列表；" + prefix
                    + "关键词添加 <关键词> <回复内容>；" + prefix + "关键词删除 <关键词>", replyId);
            return;
        }
        if (!settings.allowGroupAdd) {
            reply(provider, group, "群内修改关键词未开启；请编辑 config/mcsqbot/keywords.yml", replyId); return;
        }
        if (settings.adminOnly && !groupAdmin && !store.config.commands.isAdmin(sender)) {
            reply(provider, group, "只有群管理员或已绑定的管理账号可以修改关键词", replyId); return;
        }
        String argument = text.substring((prefix + (adding ? "关键词添加 " : "关键词删除 ")).length()).strip();
        try {
            if (adding) {
                String[] parts = argument.split("\\s+", 2);
                if (parts.length != 2) {
                    reply(provider, group, "用法：" + prefix + "关键词添加 <关键词> <回复内容>", replyId); return;
                }
                store.keywords.add(parts[0], parts[1], "contains");
                reply(provider, group, "已保存关键词：" + parts[0], replyId);
            } else {
                if (argument.isBlank() || argument.contains(" ")) {
                    reply(provider, group, "用法：" + prefix + "关键词删除 <关键词>", replyId); return;
                }
                boolean removed = store.keywords.remove(argument);
                reply(provider, group, removed ? "已删除关键词：" + argument : "未找到关键词：" + argument, replyId);
            }
        } catch (IOException e) {
            LOGGER.warn("MCSQBot 关键词保存失败", e);
            reply(provider, group, "关键词保存失败：" + e.getMessage(), replyId);
        }
    }

    private void handleCommandExecution(String provider, String group, String sender, String command,
                                       String argument, String replyId, boolean groupAdmin) {
        Config.CommandExecution settings = store.config.commands.execution;
        if (!settings.enabled) {
            reply(provider, group, "指令功能未开启；请在 config.yml 的 commands.execution.enabled 中开启", replyId);
            return;
        }
        if ("指令执行".equals(command) && !settings.allowDirect) {
            reply(provider, group, "直接输入 Minecraft 指令未开启；请在 config.yml 的 commands.execution.allowDirect 中开启", replyId);
            return;
        }
        if (!"指令执行".equals(command) && !settings.presetsEnabled) {
            reply(provider, group, "指令预设模块未开启；请在 config.yml 的 commands.execution.presetsEnabled 中开启", replyId);
            return;
        }
        if (settings.adminOnly && !groupAdmin && !store.config.commands.isAdmin(sender)) {
            reply(provider, group, "仅群管理员或已绑定的管理账号可以使用指令功能", replyId);
            return;
        }
        String prefix = store.config.commands.prefix;
        switch (command) {
            case "指令" -> {
                if (argument.isBlank() || argument.codePoints().anyMatch(Character::isWhitespace)) {
                    reply(provider, group, "用法：" + prefix + "指令 <预设名称>", replyId);
                    return;
                }
                CommandPresetStore.Preset preset = store.commandPresets.find(argument);
                if (preset == null) {
                    reply(provider, group, "未找到指令预设：" + argument, replyId);
                    return;
                }
                executeServerCommand(provider, group, sender, preset.command(), "预设 " + preset.name(), replyId);
            }
            case "指令执行" -> {
                if (argument.isBlank()) {
                    reply(provider, group, "用法：" + prefix + "指令执行 <Minecraft 指令>", replyId);
                    return;
                }
                executeServerCommand(provider, group, sender, argument, "直接指令", replyId);
            }
            case "指令预设添加" -> {
                String[] parts = argument.split("\\s+", 2);
                if (parts.length != 2) {
                    reply(provider, group, "用法：" + prefix + "指令预设添加 <名称> <具体指令>", replyId);
                    return;
                }
                try {
                    boolean replaced = store.commandPresets.add(parts[0], parts[1]);
                    reply(provider, group, (replaced ? "已更新" : "已添加") + "指令预设：" + parts[0], replyId);
                } catch (IOException | RuntimeException e) {
                    reply(provider, group, "保存指令预设失败：" + e.getMessage(), replyId);
                }
            }
            case "指令预设删除" -> {
                if (argument.isBlank() || argument.codePoints().anyMatch(Character::isWhitespace)) {
                    reply(provider, group, "用法：" + prefix + "指令预设删除 <名称>", replyId);
                    return;
                }
                try {
                    boolean removed = store.commandPresets.remove(argument);
                    reply(provider, group, removed ? "已删除指令预设：" + argument : "未找到指令预设：" + argument, replyId);
                } catch (IOException | RuntimeException e) {
                    reply(provider, group, "删除指令预设失败：" + e.getMessage(), replyId);
                }
            }
            case "指令预设列表" -> {
                java.util.List<CommandPresetStore.Preset> presets = store.commandPresets.list();
                if (presets.isEmpty()) {
                    reply(provider, group, "尚无指令预设", replyId);
                    return;
                }
                String list = presets.stream().limit(20)
                        .map(CommandPresetStore.Preset::name)
                        .collect(java.util.stream.Collectors.joining("、"));
                reply(provider, group, "指令预设：" + list + (presets.size() > 20 ? "、…" : ""), replyId);
            }
            default -> reply(provider, group, "未知的指令功能", replyId);
        }
    }

    private void executeServerCommand(String provider, String group, String sender, String command,
                                      String label, String replyId) {
        final String normalized;
        try { normalized = CommandPresetStore.normalizeCommand(command); }
        catch (IllegalArgumentException e) { reply(provider, group, e.getMessage(), replyId); return; }
        MinecraftServer server = minecraft;
        if (server == null) {
            reply(provider, group, "Minecraft 服务端尚未就绪，指令未执行", replyId);
            return;
        }
        server.execute(() -> {
            try {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), normalized);
                LOGGER.info("MCSQBot 群 {} 的管理账号 {} 执行了{}", group, sender, label);
                reply(provider, group, "指令已提交服务端执行", replyId);
            } catch (RuntimeException e) {
                LOGGER.warn("MCSQBot 群指令执行失败：{}", e.toString());
                reply(provider, group, "指令执行失败：" + e.getMessage(), replyId);
            }
        });
    }

    private static final class BindingRejectedException extends IllegalStateException {
        BindingRejectedException(String message) { super(message); }
    }

    synchronized void bind(Store.Binding binding) throws IOException { applyBinding(binding, false, true); }

    synchronized void applyBinding(Store.Binding binding, boolean remove, boolean relay) throws IOException {
        if (binding == null || binding.provider() == null || binding.qqId() == null || binding.uuid() == null || binding.gameName() == null) throw new IllegalArgumentException("Invalid binding");
        if (!store.config.whitelist.enabled) throw new IllegalStateException("白名单绑定模块未启用");
        if (!binding.gameName().matches("[A-Za-z0-9_]{3,16}")) throw new IllegalArgumentException("游戏名格式无效");
        UUID.fromString(binding.uuid());
        if (remove) store.bindings.entrySet().removeIf(e -> e.getValue().provider().equals(binding.provider())
                && e.getValue().qqId().equals(binding.qqId()) && e.getValue().uuid().equals(binding.uuid()));
        else {
            Store.Binding existing = store.bindings.values().stream()
                    .filter(b -> b.uuid().equals(binding.uuid()))
                    .sorted(java.util.Comparator.comparing(Store.Binding::provider).thenComparing(Store.Binding::qqId))
                    .findFirst().orElse(null);
            if (existing != null) {
                if (existing.provider().equals(binding.provider()) && existing.qqId().equals(binding.qqId()))
                    throw new BindingRejectedException("此ID已经被你绑定");
                String qqNumber = existing.qqNumber().isBlank() ? "未记录" : existing.qqNumber();
                throw new BindingRejectedException("此ID已经被他人（QQ号：" + qqNumber + "）绑定");
            }
            java.util.List<Store.Binding> ownedBindings = store.bindings.values().stream()
                    .filter(b -> b.provider().equals(binding.provider()) && b.qqId().equals(binding.qqId()))
                    .sorted(java.util.Comparator.comparing(Store.Binding::gameName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            if (ownedBindings.size() >= store.config.whitelist.maxBindingsPerQq) {
                String ids = ownedBindings.stream().map(Store.Binding::gameName).distinct().sorted().collect(java.util.stream.Collectors.joining(","));
                throw new BindingRejectedException("此 QQ 成员已达到绑定上限（" + store.config.whitelist.maxBindingsPerQq
                        + "）\n已绑定ID 分别是 " + ids);
            }
            store.bindings.entrySet().removeIf(e -> e.getValue().uuid().equals(binding.uuid()));
            store.bindings.put(Store.bindingKey(binding), binding);
        }
        store.saveBindings();
        if (store.config.whitelist.enabled && store.config.whitelist.syncVanilla)
            whitelist(remove ? "remove" : "add", binding.gameName());
        if (relay) bridge.binding(binding, remove);
    }

    synchronized void unbind(String provider, String qqId) throws IOException {
        for (Store.Binding binding : store.bindings.values().stream()
                .filter(b -> b.provider().equals(provider) && b.qqId().equals(qqId)).toList())
            applyBinding(binding, true, true);
    }

    synchronized void unbindByIdOrNumber(String provider, String target) throws IOException {
        for (Store.Binding binding : store.bindings.values().stream()
                .filter(b -> b.provider().equals(provider)
                        && (b.qqId().equals(target) || b.qqNumber().equals(target))).toList())
            applyBinding(binding, true, true);
    }

    void handleGroupLeave(String provider, String group, String member) {
        if (store == null || !store.config.whitelist.enabled || !store.config.whitelist.unbindOnGroupLeave
                || member == null || member.isBlank()) return;
        Config.Bot bot = profile(provider);
        if (bot == null || !bot.enabled || !bot.hasGroup(group)) return;
        try {
            unbind(provider, member);
            LOGGER.info("MCSQBot 成员 {} 离开群 {}，已解绑白名单", member, group);
        } catch (IOException e) { LOGGER.warn("MCSQBot 退群解绑失败: {}", member, e); }
    }

    private void whitelist(String action, String player) {
        if (!player.matches("[A-Za-z0-9_]{3,16}")) return;
        minecraft.execute(() -> minecraft.getCommands().performPrefixedCommand(
                minecraft.createCommandSourceStack(), "whitelist " + action + " " + player));
    }

    private synchronized void stop() {
        if (store != null && store.config.relay.events.serverStop && minecraft != null)
            minecraft.getPlayerList().broadcastSystemMessage(Component.literal("[MCSQBot] 服务器正在关闭"), false);
        if (onlineTime != null) {
            try { onlineTime.checkpoint(); }
            catch (IOException e) { LOGGER.warn("Could not save today's online time", e); }
        }
        botStartGeneration++;
        pendingBotStarts.values().forEach(task -> task.cancel(false));
        pendingBotStarts.clear();
        pendingLeaveNotices.values().forEach(task -> task.cancel(false));
        pendingLeaveNotices.clear();
        pendingLeaveNoticeIds.clear();
        botStarter.shutdownNow();
        if (bridge != null && store != null && store.config.relay.events.serverStop) {
            for (QqAdapter bot : bridge.bots.values()) {
                try {
                    bot.notifyGroups("[" + store.config.server.name + "] 游戏服务端正在关闭")
                            .get(5, TimeUnit.SECONDS);
                } catch (Exception e) { LOGGER.warn("MCSQBot 关服通知发送失败: {}", e.toString()); }
            }
        }
        if (bridge != null) for (QqAdapter bot : bridge.bots.values()) bot.close();
        if (panel != null) panel.close();
    }
}
