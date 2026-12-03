package cn.mcsqbot;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class Bridge {
    record Event(String id, String origin, String kind, String group, String label, String author, String content, int hops) { }
    record BindingEvent(String id, Store.Binding binding, boolean remove, int hops) { }
    private final Store store;
    private final MinecraftServer server;
    private final McsqBotMod mod;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<String, Long> seen = new ConcurrentHashMap<>();
    volatile Map<String, QqAdapter> bots = Map.of();

    Bridge(Store store, MinecraftServer server, McsqBotMod mod) { this.store = store; this.server = server; this.mod = mod; }

    void game(String name, String message) {
        if (!store.config.relay.chat.gameToQq) return;
        notice(name, message);
    }

    void notice(String name, String message) {
        accept(new Event(UUID.randomUUID().toString(), store.config.server.id, "game", "",
                clean(store.config.server.name, 40), clean(name, 40), clean(message, 400), 0), false);
    }

    void qq(String provider, String group, String sender, String name, String message) {
        if (!store.config.relay.chat.qqToGame) return;
        String author = displayQqAuthor(store.bindings.values(), provider, sender, name);
        accept(new Event(UUID.randomUUID().toString(), store.config.server.id, "qq", group,
                groupLabel(store.config, provider, group), author, clean(message, 400), 0), false);
    }

    static String displayQqAuthor(java.util.Collection<Store.Binding> bindings, String provider,
                                  String sender, String name) {
        return bindings.stream()
                .filter(binding -> binding.provider().equals(provider) && binding.qqId().equals(sender))
                .map(Store.Binding::gameName).sorted(String.CASE_INSENSITIVE_ORDER).findFirst()
                .orElseGet(() -> shortNickname(name));
    }

    static String shortNickname(String name) {
        String clean = clean(name, 80);
        if (clean.isBlank()) return "群成员";
        int end = clean.offsetByCodePoints(0, Math.min(5, clean.codePointCount(0, clean.length())));
        return clean.substring(0, end);
    }

    void peer(Event event) { accept(event, true); }

    void binding(Store.Binding binding, boolean remove) {
        peerBinding(new BindingEvent(UUID.randomUUID().toString(), binding, remove, 0), false);
    }

    void peerBinding(BindingEvent e, boolean inbound) {
        if (e == null || e.id() == null || e.id().length() > 100 || e.binding() == null || e.hops() > 8) return;
        if (seen.putIfAbsent(e.id(), System.currentTimeMillis()) != null) return;
        if (inbound) {
            try { mod.applyBinding(e.binding(), e.remove(), false); }
            catch (Exception ex) { McsqBotMod.LOGGER.warn("Remote binding rejected", ex); return; }
        }
        if (e.hops() >= 8) return;
        for (Config.Peer peer : store.config.server.cluster.peers) {
            if (peer == null || peer.url == null || !peer.url.startsWith("http")) continue;
            try {
                URI uri = URI.create(peer.url.replaceAll("/+$", "") + "/api/peer/binding");
                BindingEvent next = new BindingEvent(e.id(), e.binding(), e.remove(), e.hops() + 1);
                HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/json")
                        .header("X-MCSQBot-Secret", store.config.server.cluster.secret)
                        .POST(HttpRequest.BodyPublishers.ofString(Store.JSON.toJson(next))).build();
                http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).exceptionally(error -> {
                    McsqBotMod.LOGGER.warn("Peer binding sync to {} failed: {}", peer.id, error.toString()); return null;
                });
            } catch (Exception ex) { McsqBotMod.LOGGER.warn("Bad peer URL {}", peer.url, ex); }
        }
    }

    private void accept(Event e, boolean fromPeer) {
        if (e == null || e.id() == null || e.id().length() > 100 || e.hops() > 8
                || e.origin() == null || e.kind() == null || e.content() == null) return;
        String message = clean(QqMessageText.readable(e.content()), 400);
        if (message.isBlank()) return;
        if (ignored(message)) return;
        if (seen.putIfAbsent(e.id(), System.currentTimeMillis()) != null) return;
        if (seen.size() > 5000) seen.entrySet().removeIf(x -> x.getValue() < System.currentTimeMillis() - 600_000);
        if (fromPeer || e.kind().equals("qq")) {
            String label = displayLabel(e);
            server.execute(() -> server.getPlayerList().broadcastSystemMessage(
                    Component.literal("[" + label + "] " + clean(e.author(), 40) + "：" + message), false));
        }
        if (e.kind().equals("game")) for (QqAdapter bot : bots.values()) bot.sendGame(e);
        if (e.hops() >= 8) return;
        for (Config.Peer peer : store.config.server.cluster.peers) {
            if (peer == null || peer.url == null || !peer.url.startsWith("http")) continue;
            try {
                URI uri = URI.create(peer.url.replaceAll("/+$", "") + "/api/peer/message");
                if (!(uri.getScheme().equals("http") || uri.getScheme().equals("https"))) continue;
                Event next = new Event(e.id(), e.origin(), e.kind(), e.group(), e.label(), e.author(), message, e.hops() + 1);
                HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/json")
                        .header("X-MCSQBot-Secret", store.config.server.cluster.secret)
                        .POST(HttpRequest.BodyPublishers.ofString(Store.JSON.toJson(next))).build();
                http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).exceptionally(error -> {
                    McsqBotMod.LOGGER.warn("Peer {} unavailable: {}", peer.id, error.toString()); return null;
                });
            } catch (Exception ex) { McsqBotMod.LOGGER.warn("Bad peer URL {}", peer.url, ex); }
        }
    }

    private boolean ignored(String message) {
        if (store.config.relay.filters.ignorePatterns == null) return false;
        for (String expression : store.config.relay.filters.ignorePatterns) {
            try {
                if (expression != null && java.util.regex.Pattern.compile(expression).matcher(message).find()) return true;
            } catch (java.util.regex.PatternSyntaxException e) {
                McsqBotMod.LOGGER.warn("Ignoring invalid relay pattern: {}", expression);
            }
        }
        return false;
    }

    static String groupLabel(Config config, String provider, String group) {
        if (config != null && config.bot != null && java.util.Objects.equals(config.bot.id, provider)) {
            Config.Group entry = config.bot.findGroup(group);
            if (entry != null) {
                String remark = clean(entry.name, 40);
                if (!remark.isBlank()) return remark;
            }
        }
        return "QQ";
    }

    static String displayLabel(Event event) {
        String label = clean(event.label(), 40);
        if (!label.isBlank()) return label;
        return "qq".equals(event.kind()) ? "QQ" : clean(event.origin(), 40);
    }

    static String clean(String input, int max) {
        if (input == null) return "";
        String s = input.replaceAll("[\\p{Cntrl}\\u00a7]", " ").strip();
        return s.length() <= max ? s : s.substring(0, max);
    }
}
