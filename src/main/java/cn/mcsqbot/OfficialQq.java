package cn.mcsqbot;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Official QQ OpenAPI v2 and Gateway client. Only one node per bot credentials. */
final class OfficialQq implements QqAdapter, WebSocket.Listener {
    private final Config.Bot profile;
    private final McsqBotMod mod;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mcsqbot-official-gateway"); t.setDaemon(true); return t;
    });
    private final AtomicInteger msgSeq = new AtomicInteger();
    private final StringBuilder frames = new StringBuilder();
    private volatile WebSocket socket;
    private volatile String token;
    private volatile long expiresAt;
    private volatile long sequence = -1;
    private volatile String sessionId;
    private volatile int heartbeatMs = 30000;
    private volatile boolean stopped;
    private volatile boolean ready;
    private volatile boolean panelSynced;
    private volatile boolean panelRetryScheduled;
    private final Object panelSyncLock = new Object();

    OfficialQq(Config.Bot profile, McsqBotMod mod) {
        this.profile = profile; this.mod = mod;
        scheduler.execute(this::connect);
        Thread.startVirtualThread(this::syncCommandPanel);
    }

    @Override public String state() { return ready ? "已连接" : "连接中或已断开"; }

    private synchronized String token() throws Exception {
        if (token != null && System.currentTimeMillis() < expiresAt - 60000) return token;
        JsonObject request = new JsonObject();
        request.addProperty("appId", profile.official.appId);
        request.addProperty("clientSecret", profile.official.appSecret);
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("https://bots.qq.com/app/getAppAccessToken"))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) throw new IllegalStateException("QQ token HTTP " + response.statusCode());
        JsonObject data = JsonParser.parseString(response.body()).getAsJsonObject();
        token = data.get("access_token").getAsString();
        expiresAt = System.currentTimeMillis() + data.get("expires_in").getAsLong() * 1000;
        return token;
    }

    private void connect() {
        if (stopped || profile.official.appId.isBlank() || profile.official.appSecret.isBlank()) return;
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create("https://api.sgroup.qq.com/gateway"))
                    .timeout(Duration.ofSeconds(10)).header("Authorization", "QQBot " + token())
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) throw new IllegalStateException("QQ gateway HTTP " + response.statusCode());
            String url = JsonParser.parseString(response.body()).getAsJsonObject().get("url").getAsString();
            http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).buildAsync(URI.create(url), this).join();
        } catch (Exception e) { McsqBotMod.LOGGER.warn("QQ gateway connect failed: {}", e.toString()); reconnect(); }
    }

    private void reconnect() {
        if (!stopped) {
            long delay;
            try { delay = Config.durationMillis(profile.official.reconnectInterval); }
            catch (RuntimeException e) { delay = 5_000; }
            scheduler.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
        }
    }

    @Override public void onOpen(WebSocket ws) { socket = ws; ws.request(1); }

    @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        synchronized (frames) {
            frames.append(data);
            if (last) {
                String frame = frames.toString(); frames.setLength(0);
                try { handle(JsonParser.parseString(frame).getAsJsonObject()); }
                catch (Exception e) { McsqBotMod.LOGGER.warn("QQ gateway frame rejected: {}", e.toString()); }
            }
        }
        ws.request(1);
        return null;
    }

    private void handle(JsonObject frame) throws Exception {
        int op = frame.get("op").getAsInt();
        if (frame.has("s") && !frame.get("s").isJsonNull()) sequence = frame.get("s").getAsLong();
        if (op == 10) {
            heartbeatMs = frame.getAsJsonObject("d").get("heartbeat_interval").getAsInt();
            if (sessionId != null && sequence >= 0) {
                JsonObject d = new JsonObject(); d.addProperty("token", "QQBot " + token());
                d.addProperty("session_id", sessionId); d.addProperty("seq", sequence); sendFrame(6, d);
            } else identify();
            scheduler.schedule(this::heartbeat, Math.max(1000, heartbeatMs * 8L / 10), TimeUnit.MILLISECONDS);
        } else if (op == 0) {
            String type = frame.has("t") ? frame.get("t").getAsString() : "";
            JsonObject d = frame.getAsJsonObject("d");
            if ("READY".equals(type)) {
                sessionId = d.get("session_id").getAsString();
                ready = true;
                McsqBotMod.LOGGER.info("QQ official gateway ready");
                mod.botConnected(profile.id, this);
                Thread.startVirtualThread(this::syncCommandPanel);
            } else if ("GROUP_MEMBER_REMOVE".equals(type)) {
                String member = get(d, "member_openid");
                if (member.isBlank()) member = get(d, "user_openid");
                mod.handleGroupLeave(profile.id, get(d, "group_openid"), member);
            } else if ("GROUP_AT_MESSAGE_CREATE".equals(type) || "GROUP_MESSAGE_CREATE".equals(type)) {
                JsonObject author = d.getAsJsonObject("author");
                if (author != null && (!author.has("bot") || !author.get("bot").getAsBoolean())) {
                    String group = get(d, "group_openid");
                    String sender = get(author, "member_openid");
                    String name = get(author, "username");
                    if (name.isBlank()) name = get(author, "nickname");
                    if (name.isBlank()) name = get(author, "nick");
                    String content = messageContent(d);
                    boolean mentioned = "GROUP_AT_MESSAGE_CREATE".equals(type)
                            || get(d, "content").strip().startsWith("@")
                            || get(d, "content").strip().startsWith("<@");
                    boolean groupAdmin = isGroupAdmin(author);
                    mod.handleQq(profile.id, group, sender, name, content,
                            get(d, "id"), mentioned, groupAdmin);
                }
            }
        } else if (op == 7 || op == 9) {
            if (op == 9) { sessionId = null; sequence = -1; }
            socket.abort(); reconnect();
        }
    }

    private void syncCommandPanel() {
        synchronized (panelSyncLock) {
            if (stopped || panelSynced) return;
            try {
                OfficialCommandPanel.sync(profile, mod.store.config, mod.store.keywords.data, http, token());
                panelSynced = true;
                McsqBotMod.LOGGER.info("QQ official command panel {} for bot {}",
                        mod.store.config.commands.registerOfficial ? "synchronized" : "disabled", profile.id);
            } catch (Exception e) {
                McsqBotMod.LOGGER.warn("QQ official command panel sync failed for bot {}: {}", profile.id, e.toString());
                if (!stopped && !panelRetryScheduled) {
                    panelRetryScheduled = true;
                    scheduler.schedule(() -> {
                        panelRetryScheduled = false;
                        Thread.startVirtualThread(this::syncCommandPanel);
                    }, 30, TimeUnit.SECONDS);
                }
            }
        }
    }

    private void identify() throws Exception {
        JsonObject d = new JsonObject(); d.addProperty("token", "QQBot " + token());
        d.addProperty("intents", (1 << 25) | (mod.store.config.whitelist.unbindOnGroupLeave ? 1 << 24 : 0));
        int[] shard = {0, 1}; d.add("shard", Store.JSON.toJsonTree(shard));
        sendFrame(2, d);
    }
    private void heartbeat() {
        if (stopped || socket == null) return;
        JsonObject body = new JsonObject(); body.addProperty("op", 1);
        body.add("d", sequence < 0 ? com.google.gson.JsonNull.INSTANCE : Store.JSON.toJsonTree(sequence));
        socket.sendText(body.toString(), true);
        scheduler.schedule(this::heartbeat, Math.max(1000, heartbeatMs * 8L / 10), TimeUnit.MILLISECONDS);
    }
    private void sendFrame(int op, JsonObject data) {
        JsonObject frame = new JsonObject(); frame.addProperty("op", op); frame.add("d", data);
        socket.sendText(frame.toString(), true);
    }
    private static String get(JsonObject object, String key) {
        return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }

    static boolean isGroupAdmin(JsonObject author) {
        String role = get(author, "member_role");
        if (role.isBlank()) role = get(author, "role");
        return "admin".equalsIgnoreCase(role) || "owner".equalsIgnoreCase(role);
    }

    static String messageContent(JsonObject message) {
        StringBuilder content = new StringBuilder(get(message, "content"));
        if (message.has("attachments") && message.get("attachments").isJsonArray()) {
            for (com.google.gson.JsonElement element : message.getAsJsonArray("attachments")) {
                if (!element.isJsonObject()) continue;
                JsonObject attachment = element.getAsJsonObject();
                String filename = firstNonblank(get(attachment, "filename"), get(attachment, "name"), get(attachment, "file"));
                String placeholder = QqMessageText.attachmentPlaceholder(filename, get(attachment, "content_type"));
                if (!content.isEmpty() && !Character.isWhitespace(content.charAt(content.length() - 1))) content.append(' ');
                content.append(placeholder);
            }
        }
        return content.toString();
    }

    private static String firstNonblank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return "";
    }

    @Override public void sendGame(Bridge.Event event) {
        for (String group : profile.groupIds()) send(group,
                "[" + Bridge.displayLabel(event) + "] <" + event.author() + "> " + event.content(), null);
    }
    @Override public CompletableFuture<Void> notifyGroups(String message) {
        if (!ready) return CompletableFuture.completedFuture(null);
        return CompletableFuture.runAsync(() -> {
            for (String group : profile.groupIds()) {
                try {
                    JsonObject body = new JsonObject();
                    body.addProperty("msg_type", 0);
                    body.addProperty("content", Bridge.clean(message, 1000));
                    body.addProperty("msg_seq", msgSeq.updateAndGet(x -> x >= 65535 ? 1 : x + 1));
                    QqAdapter.post(http, URI.create("https://api.sgroup.qq.com/v2/groups/" + group + "/messages"),
                            body.toString(), "QQBot " + token()).join();
                } catch (Exception e) { McsqBotMod.LOGGER.warn("MCSQBot 群通知发送到群 {} 失败: {}", group, e.toString()); }
            }
        });
    }
    @Override public void reply(String group, String message, String replyId) { send(group, message, replyId); }
    @Override public void replyImage(String group, byte[] png, String replyId) {
        if (group == null || group.isBlank() || stopped) return;
        Thread.startVirtualThread(() -> {
            try {
                JsonObject upload = new JsonObject();
                upload.addProperty("file_type", 1);
                upload.addProperty("file_data", Base64.getEncoder().encodeToString(png));
                upload.addProperty("srv_send_msg", false);
                String root = "https://api.sgroup.qq.com/v2/groups/" + group;
                JsonObject response = JsonParser.parseString(QqAdapter.post(http, URI.create(root + "/files"),
                        upload.toString(), "QQBot " + token()).join()).getAsJsonObject();
                JsonObject data = response.has("data") && response.get("data").isJsonObject()
                        ? response.getAsJsonObject("data") : response;
                if (!data.has("file_info")) throw new IllegalStateException("QQ media upload returned no file_info");
                JsonObject media = data.get("file_info").isJsonObject()
                        ? data.getAsJsonObject("file_info") : new JsonObject();
                if (!data.get("file_info").isJsonObject()) media.add("file_info", data.get("file_info"));
                JsonObject body = new JsonObject();
                body.addProperty("msg_type", 7);
                body.addProperty("content", "");
                body.addProperty("msg_seq", msgSeq.updateAndGet(x -> x >= 65535 ? 1 : x + 1));
                if (replyId != null && !replyId.isBlank()) body.addProperty("msg_id", replyId);
                body.add("media", media);
                QqAdapter.post(http, URI.create(root + "/messages"), body.toString(), "QQBot " + token()).join();
            } catch (Exception e) { McsqBotMod.LOGGER.warn("QQ official image reply failed for group {}: {}", group, e.toString()); }
        });
    }
    private void send(String group, String message, String replyId) {
        if (group == null || group.isBlank()) return;
        scheduler.execute(() -> {
            try {
                JsonObject body = new JsonObject(); body.addProperty("msg_type", 0);
                body.addProperty("content", Bridge.clean(message, 1000));
                body.addProperty("msg_seq", msgSeq.updateAndGet(x -> x >= 65535 ? 1 : x + 1));
                if (replyId != null && !replyId.isBlank()) body.addProperty("msg_id", replyId);
                QqAdapter.post(http, URI.create("https://api.sgroup.qq.com/v2/groups/" + group + "/messages"),
                        body.toString(), "QQBot " + token()).join();
            } catch (Exception e) { McsqBotMod.LOGGER.warn("QQ official send failed for group {}: {}", group, e.toString()); }
        });
    }

    @Override public void onError(WebSocket ws, Throwable error) {
        if (ready && !stopped) mod.botDisconnected(profile.id, this);
        ready = false; McsqBotMod.LOGGER.warn("QQ gateway disconnected", error); reconnect();
    }
    @Override public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        if (ready && !stopped) mod.botDisconnected(profile.id, this);
        ready = false;
        McsqBotMod.LOGGER.warn("QQ gateway closed: {} {}", code, reason);
        if (code == 4006 || code == 4007 || code == 4013 || code == 4014) { sessionId = null; sequence = -1; }
        reconnect(); return null;
    }
    @Override public void close() { stopped = true; ready = false; if (socket != null) socket.abort(); scheduler.shutdownNow(); }
}
