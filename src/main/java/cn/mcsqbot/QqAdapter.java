package cn.mcsqbot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

interface QqAdapter extends AutoCloseable {
    void sendGame(Bridge.Event event);
    default void reply(String group, String message, String replyId) { }
    default void replyImage(String group, byte[] png, String replyId) { }
    default CompletableFuture<Void> notifyGroups(String message) { return CompletableFuture.completedFuture(null); }
    default String state() { return "已配置"; }
    @Override default void close() { }

    static QqAdapter create(Store store, McsqBotMod mod, Config.Bot profile) {
        return switch (profile.mode) {
            case "official" -> new OfficialQq(profile, mod);
            case "onebot" -> new OneBotQq(profile, mod);
            default -> null;
        };
    }

    static CompletableFuture<String> post(HttpClient client, URI uri, String body, String auth) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json");
        if (auth != null && !auth.isBlank()) b.header("Authorization", auth);
        return client.sendAsync(b.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString()).thenApply(response -> {
            if (response.statusCode() / 100 != 2) throw new IllegalStateException("HTTP " + response.statusCode() + ": " + response.body());
            return response.body();
        });
    }
}

final class OneBotQq implements QqAdapter {
    private final Config.Bot profile;
    private final McsqBotMod mod;
    private final HttpClient http = HttpClient.newHttpClient();
    private final ScheduledExecutorService checker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "mcsqbot-onebot-check"); thread.setDaemon(true); return thread;
    });
    private volatile boolean connected;
    private volatile boolean closed;

    OneBotQq(Config.Bot profile, McsqBotMod mod) {
        this.profile = profile; this.mod = mod;
        long intervalMs;
        try { intervalMs = Math.max(1_000L, Config.durationMillis(profile.onebot.healthCheckInterval)); }
        catch (RuntimeException e) { intervalMs = 5_000L; }
        checker.scheduleWithFixedDelay(this::checkStatus, 0, intervalMs, TimeUnit.MILLISECONDS);
    }
    @Override public String state() { return connected ? "HTTP API 已连接" : "HTTP API 等待连接"; }
    @Override public void sendGame(Bridge.Event event) {
        for (String group : profile.groupIds()) {
            JsonObject body = new JsonObject();
            body.addProperty("group_id", group);
            body.addProperty("message", "[" + Bridge.displayLabel(event) + "] <" + event.author() + "> " + event.content());
            send(body);
        }
    }
    @Override public void reply(String group, String message, String replyId) {
        JsonObject body = new JsonObject();
        body.addProperty("group_id", group);
        body.addProperty("message", message);
        send(body);
    }
    @Override public void replyImage(String group, byte[] png, String replyId) {
        JsonObject body = new JsonObject();
        body.addProperty("group_id", group);
        JsonObject image = new JsonObject();
        image.addProperty("type", "image");
        JsonObject data = new JsonObject();
        data.addProperty("file", "base64://" + Base64.getEncoder().encodeToString(png));
        image.add("data", data);
        JsonArray message = new JsonArray();
        message.add(image);
        body.add("message", message);
        send(body);
    }

    @Override public CompletableFuture<Void> notifyGroups(String message) {
        if (!connected) return CompletableFuture.completedFuture(null);
        String apiRoot = profile.onebot.apiUrl.replaceAll("/+$", "");
        String auth = profile.onebot.accessToken.isBlank() ? "" : "Bearer " + profile.onebot.accessToken;
        CompletableFuture<?>[] sends = profile.groupIds().stream().map(group -> {
            JsonObject body = new JsonObject();
            body.addProperty("group_id", group);
            body.addProperty("message", message);
            URI uri = URI.create(apiRoot + "/send_group_msg");
            return QqAdapter.post(http, uri, body.toString(), auth);
        }).toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(sends);
    }

    private void checkStatus() {
        try {
            URI uri = URI.create(profile.onebot.apiUrl.replaceAll("/+$", "") + "/get_status");
            String auth = profile.onebot.accessToken.isBlank() ? "" : "Bearer " + profile.onebot.accessToken;
            QqAdapter.post(http, uri, "{}", auth)
                    .thenAccept(response -> {
                        JsonObject result = JsonParser.parseString(response).getAsJsonObject();
                        stateChanged(!result.has("status") || "ok".equalsIgnoreCase(result.get("status").getAsString()));
                    }).exceptionally(error -> { stateChanged(false); return null; });
        } catch (RuntimeException e) { stateChanged(false); }
    }
    private synchronized void stateChanged(boolean next) {
        if (closed || connected == next) return;
        connected = next;
        if (next) mod.botConnected(profile.id, this);
        else mod.botDisconnected(profile.id, this);
    }
    private void send(JsonObject body) {
        try {
            URI uri = URI.create(profile.onebot.apiUrl.replaceAll("/+$", "") + "/send_group_msg");
            String auth = profile.onebot.accessToken.isBlank() ? "" : "Bearer " + profile.onebot.accessToken;
            QqAdapter.post(http, uri, body.toString(), auth)
                    .exceptionally(e -> { stateChanged(false); McsqBotMod.LOGGER.warn("OneBot send failed", e); return null; });
        } catch (Exception e) { McsqBotMod.LOGGER.warn("Bad OneBot API URL", e); }
    }
    @Override public void close() { closed = true; checker.shutdownNow(); }
}
