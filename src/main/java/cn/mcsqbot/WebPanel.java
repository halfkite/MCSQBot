package cn.mcsqbot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.Executors;

final class WebPanel implements AutoCloseable {
    private final McsqBotMod mod;
    private final Store store;
    private final HttpServer server;
    private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    WebPanel(McsqBotMod mod, Store store) throws IOException {
        this.mod = mod; this.store = store;
        server = HttpServer.create(new InetSocketAddress(store.config.server.web.host, store.config.server.web.port), 0);
        server.setExecutor(executor);
        server.createContext("/", this::route);
        server.start();
    }

    private void route(HttpExchange x) throws IOException {
        try {
            String path = x.getRequestURI().getPath();
            String method = x.getRequestMethod();
            if (path.equals("/") && method.equals("GET")) {
                x.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                respond(x, 200, new String(getClass().getResourceAsStream("/mcsqbot-panel.html").readAllBytes(), StandardCharsets.UTF_8));
                return;
            }
            if (path.equals("/api/peer/message") && method.equals("POST")) {
                if (!secret(requestSecret(x), store.config.server.cluster.secret)) { respond(x, 401, "Unauthorized"); return; }
                Bridge.Event event = Store.JSON.fromJson(body(x), Bridge.Event.class);
                mod.bridge.peer(event);
                respond(x, 204, ""); return;
            }
            if (path.equals("/api/peer/binding") && method.equals("POST")) {
                if (!secret(requestSecret(x), store.config.server.cluster.secret)) { respond(x, 401, "Unauthorized"); return; }
                mod.bridge.peerBinding(Store.JSON.fromJson(body(x), Bridge.BindingEvent.class), true);
                respond(x, 204, ""); return;
            }
            if ((path.equals("/api/onebot") || path.startsWith("/api/onebot/")) && method.equals("POST")) {
                String id = path.equals("/api/onebot") ? null : path.substring("/api/onebot/".length());
                Config.Bot profile;
                if (id == null) {
                    Config.Bot candidate = store.config.bot;
                    profile = candidate != null && candidate.enabled && "onebot".equals(candidate.mode) ? candidate : null;
                } else profile = mod.profile(id);
                if (profile == null || !profile.enabled || !"onebot".equals(profile.mode)
                        || !secret(requestSecret(x), profile.onebot.eventSecret)) {
                    respond(x, 401, "Unauthorized"); return;
                }
                JsonObject event = JsonParser.parseString(body(x)).getAsJsonObject();
                if (get(event, "post_type").equals("message") && get(event, "message_type").equals("group")
                        && !get(event, "user_id").equals(get(event, "self_id"))) {
                    String group = get(event, "group_id"), sender = get(event, "user_id");
                    JsonObject author = event.has("sender") ? event.getAsJsonObject("sender") : new JsonObject();
                    String role = get(author, "role");
                    boolean groupAdmin = "admin".equalsIgnoreCase(role) || "owner".equalsIgnoreCase(role);
                    mod.handleQq(profile.id, group, sender,
                            get(author, "card").isBlank() ? get(author, "nickname") : get(author, "card"), oneBotMessage(event),
                            get(event, "message_id"), mentioned(event), groupAdmin);
                } else if ("notice".equals(get(event, "post_type"))
                        && "group_decrease".equals(get(event, "notice_type"))
                        && !"kick_me".equals(get(event, "sub_type"))) {
                    mod.handleGroupLeave(profile.id, get(event, "group_id"), get(event, "user_id"));
                }
                respond(x, 204, ""); return;
            }
            if (!authorized(x)) { respond(x, 401, "Unauthorized"); return; }
            x.getResponseHeaders().set("Cache-Control", "no-store");
            x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            if (path.equals("/api/status") && method.equals("GET")) {
                JsonObject status = new JsonObject();
                status.addProperty("serverId", store.config.server.id);
                status.addProperty("serverName", store.config.server.name);
                status.addProperty("bindingCount", store.bindings.size());
                status.addProperty("onlinePlayers", mod.minecraft == null ? 0 : mod.minecraft.getPlayerCount());
                JsonArray bots = new JsonArray();
                Config.Bot profile = store.config.bot;
                if (profile != null) {
                    JsonObject item = new JsonObject();
                    item.addProperty("id", profile.id);
                    item.addProperty("name", profile.name);
                    item.addProperty("mode", profile.mode);
                    item.addProperty("enabled", profile.enabled);
                    QqAdapter adapter = mod.bridge == null ? null : mod.bridge.bots.get(profile.id);
                    item.addProperty("state", adapter == null ? "未连接" : adapter.state());
                    bots.add(item);
                }
                status.add("bots", bots);
                respond(x, 200, status.toString()); return;
            }
            if (path.equals("/api/config") && method.equals("GET")) {
                Config copy = Store.JSON.fromJson(Store.JSON.toJson(store.config), Config.class);
                copy.normalizeDefaults();
                copy.server.web.adminToken = "";
                copy.server.cluster.secret = "";
                copy.keywords.rules = null;
                if (copy.bot != null) {
                    copy.bot.official.appSecret = "";
                    copy.bot.onebot.accessToken = "";
                    copy.bot.onebot.eventSecret = "";
                }
                respond(x, 200, Store.JSON.toJson(copy)); return;
            }
            if (path.equals("/api/keywords") && method.equals("GET")) {
                respond(x, 200, Store.JSON.toJson(store.keywords.data)); return;
            }
            if (path.equals("/api/keywords") && method.equals("PUT")) {
                try {
                    KeywordStore.Data next = Store.JSON.fromJson(body(x), KeywordStore.Data.class);
                    boolean panelChanged = store.keywords.data.allowGroupAdd != next.allowGroupAdd
                            || store.keywords.data.adminOnly != next.adminOnly;
                    store.keywords.replace(next);
                    if (panelChanged) mod.restartQq();
                    respond(x, 200, "{\"ok\":true}");
                } catch (IOException | RuntimeException e) { respond(x, 400, "Invalid keywords: " + e.getMessage()); }
                return;
            }
            if (path.equals("/api/config") && method.equals("PUT")) {
                Config next = Store.JSON.fromJson(body(x), Config.class);
                if (next == null) {
                    respond(x, 400, "Invalid config"); return;
                }
                if (next.keywords != null && next.keywords.rules != null && !next.keywords.rules.isEmpty()) {
                    respond(x, 400, "Invalid config: keywords.rules belongs in keywords.yml"); return;
                }
                next.normalizeDefaults();
                Config old = store.config;
                if (next.server.web.adminToken.isBlank()) next.server.web.adminToken = old.server.web.adminToken;
                if (next.server.cluster.secret.isBlank()) next.server.cluster.secret = old.server.cluster.secret;
                preserveBotSecrets(old, next);
                try {
                    Store.validateConfig(next);
                } catch (IOException | RuntimeException e) {
                    respond(x, 400, "Invalid config: " + e.getMessage()); return;
                }
                if (!validBotForWeb(next.bot)) {
                    respond(x, 400, "Invalid bot config"); return;
                }
                store.config = next;
                store.saveConfig();
                mod.restartQq();
                respond(x, 200, "{\"ok\":true,\"note\":\"Port/host changes take effect after server restart\"}"); return;
            }
            if (path.equals("/api/bots/reload") && method.equals("POST")) {
                mod.restartQq(); respond(x, 200, "{\"ok\":true}"); return;
            }
            if (path.equals("/api/bindings") && method.equals("GET")) {
                respond(x, 200, Store.JSON.toJson(store.bindings.values())); return;
            }
            if (path.equals("/api/bindings") && method.equals("POST")) {
                if (!store.config.whitelist.enabled) { respond(x, 403, "Whitelist module disabled"); return; }
                Store.Binding binding = Store.JSON.fromJson(body(x), Store.Binding.class);
                if (binding == null || binding.provider() == null || mod.profile(binding.provider()) == null || binding.qqId() == null
                        || binding.qqId().isBlank() || binding.qqNumber() == null
                        || !binding.qqNumber().matches("[0-9]{5,20}")
                        || binding.uuid() == null || binding.gameName() == null) {
                    respond(x, 400, "Invalid binding"); return;
                }
                try { java.util.UUID.fromString(binding.uuid()); }
                catch (Exception e) { respond(x, 400, "Invalid UUID"); return; }
                mod.bind(binding); respond(x, 200, "{\"ok\":true}"); return;
            }
            if (path.equals("/api/bindings") && method.equals("DELETE")) {
                if (!store.config.whitelist.enabled) { respond(x, 403, "Whitelist module disabled"); return; }
                JsonObject data = JsonParser.parseString(body(x)).getAsJsonObject();
                mod.unbind(get(data, "provider"), get(data, "qqId"));
                respond(x, 200, "{\"ok\":true}"); return;
            }
            respond(x, 404, "Not found");
        } catch (Exception e) {
            McsqBotMod.LOGGER.warn("Web request failed", e);
            respond(x, 400, "Bad request");
        } finally { x.close(); }
    }

    private static String requestSecret(HttpExchange x) {
        String current = x.getRequestHeaders().getFirst("X-MCSQBot-Secret");
        return current != null ? current : x.getRequestHeaders().getFirst("X-QQHT-Secret");
    }

    private boolean authorized(HttpExchange x) {
        String h = x.getRequestHeaders().getFirst("Authorization");
        return h != null && h.startsWith("Bearer ") && secret(h.substring(7), store.config.server.web.adminToken);
    }

    static boolean validBotForWeb(Config.Bot bot) {
        if (bot == null) return true;
        if (bot.id == null || !bot.id.matches("[A-Za-z0-9_-]{1,40}")
                || bot.mode == null || !bot.mode.matches("official|onebot")
                || bot.groups == null || bot.groups.stream().anyMatch(g -> g == null || g.id == null || g.id.isBlank()))
            return false;
        try {
            Config.durationMillis(bot.connectDelay);
            if (Config.durationMillis(bot.official.reconnectInterval) < 1) return false;
            long healthMs = Config.durationMillis(bot.onebot.healthCheckInterval);
            if (healthMs < 1_000 || healthMs > 3_600_000) return false;
        } catch (RuntimeException e) {
            return false;
        }
        if (bot.enabled && "official".equals(bot.mode) && (bot.official.appId == null || bot.official.appId.isBlank()))
            return false;
        if (bot.enabled && "onebot".equals(bot.mode) && (bot.onebot.apiUrl == null || bot.onebot.apiUrl.isBlank()))
            return false;
        return true;
    }

    static void preserveBotSecrets(Config old, Config next) {
        if (old == null || old.bot == null || next == null || next.bot == null) return;
        if (!old.bot.id.equals(next.bot.id)) return;
        if (next.bot.official.appSecret.isBlank()) next.bot.official.appSecret = old.bot.official.appSecret;
        if (next.bot.onebot.accessToken.isBlank()) next.bot.onebot.accessToken = old.bot.onebot.accessToken;
        if (next.bot.onebot.eventSecret.isBlank()) next.bot.onebot.eventSecret = old.bot.onebot.eventSecret;
    }

    private boolean secret(String input, String expected) {
        return input != null && expected != null && !expected.isBlank() && MessageDigest.isEqual(
                input.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }

    private static String body(HttpExchange x) throws IOException {
        byte[] data = x.getRequestBody().readNBytes(65537);
        if (data.length > 65536) throw new IOException("Request too large");
        return new String(data, StandardCharsets.UTF_8);
    }

    private static String get(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }

    static String oneBotMessage(JsonObject event) {
        if (!event.has("message") || event.get("message").isJsonNull()) return get(event, "raw_message");
        if (event.get("message").isJsonPrimitive()) {
            String structured = event.get("message").getAsString();
            return structured.isBlank() ? get(event, "raw_message") : structured;
        }
        if (!event.get("message").isJsonArray()) return get(event, "raw_message");
        StringBuilder text = new StringBuilder();
        for (com.google.gson.JsonElement item : event.getAsJsonArray("message")) {
            if (!item.isJsonObject()) continue;
            JsonObject segment = item.getAsJsonObject();
            String type = get(segment, "type");
            JsonObject data = segment.has("data") && segment.get("data").isJsonObject()
                    ? segment.getAsJsonObject("data") : new JsonObject();
            if ("text".equals(type)) text.append(get(data, "text"));
            else if ("face".equals(type) || "mface".equals(type) || "emoji".equals(type)) text.append("[表情]");
            else if ("image".equals(type)) text.append("[图片]");
            else if ("at".equals(type)) text.append("[CQ:at,qq=").append(get(data, "qq")).append("] ");
            else if ("reply".equals(type)) { /* replies carry no user-visible text */ }
            else if ("record".equals(type) || "audio".equals(type)) text.append("[语音]");
            else if ("video".equals(type)) text.append("[视频]");
            else if ("file".equals(type)) text.append(QqMessageText.filePlaceholder(firstNonblank(
                    get(data, "name"), get(data, "filename"), get(data, "file_name"), get(data, "file"), get(data, "path"))));
            else if ("json".equals(type) || "xml".equals(type)) text.append("[卡片消息]");
            else text.append("[消息]");
        }
        return text.isEmpty() ? get(event, "raw_message") : text.toString();
    }

    private static String firstNonblank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return "";
    }

    private static boolean mentioned(JsonObject event) {
        String self = get(event, "self_id");
        if (self.isBlank()) return false;
        String raw = get(event, "raw_message");
        if (raw.contains("[CQ:at,qq=" + self + "]") || raw.contains("[CQ:at,qq=" + self + ",")) return true;
        if (event.has("message") && event.get("message").isJsonArray()) {
            for (com.google.gson.JsonElement item : event.getAsJsonArray("message")) {
                if (!item.isJsonObject()) continue;
                JsonObject segment = item.getAsJsonObject();
                if (!"at".equals(get(segment, "type")) || !segment.has("data") || !segment.get("data").isJsonObject()) continue;
                if (self.equals(get(segment.getAsJsonObject("data"), "qq"))) return true;
            }
        }
        return false;
    }

    private static void respond(HttpExchange x, int code, String data) throws IOException {
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        if (code == 204) { x.sendResponseHeaders(204, -1); return; }
        x.sendResponseHeaders(code, bytes.length);
        x.getResponseBody().write(bytes);
    }

    @Override public void close() { server.stop(0); executor.close(); }
}
