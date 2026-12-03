package cn.mcsqbot;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class WebPanelTest {
    @TempDir Path dir;

    @Test void accountApiRedactsAndPreservesSecrets() throws Exception {
        Store store = new Store(dir);
        try (ServerSocket socket = new ServerSocket(0)) { store.config.server.web.port = socket.getLocalPort(); }
        Config.Bot profile = new Config.Bot();
        profile.id = "official-main";
        profile.name = "主账号";
        profile.official.appId = "123";
        profile.official.appSecret = "original-secret";
        profile.enabled = true;
        profile.groups.add(new Config.Group("group-1", "10001", "主群"));
        store.config.bot = profile;
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        HttpClient http = HttpClient.newHttpClient();
        try (WebPanel panel = new WebPanel(mod, store)) {
            URI uri = URI.create("http://127.0.0.1:" + store.config.server.web.port + "/api/config");
            HttpResponse<String> unauthorized = http.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauthorized.statusCode());
            HttpResponse<String> fetched = http.send(HttpRequest.newBuilder(uri)
                    .header("Authorization", "Bearer " + store.config.server.web.adminToken).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, fetched.statusCode());
            assertFalse(fetched.body().contains("original-secret"));
            JsonObject config = JsonParser.parseString(fetched.body()).getAsJsonObject();
            assertEquals("", config.getAsJsonObject("bot").getAsJsonObject("official").get("appSecret").getAsString());
            JsonObject execution = config.getAsJsonObject("commands").getAsJsonObject("execution");
            assertFalse(execution.get("presetsEnabled").getAsBoolean());
            execution.addProperty("presetsEnabled", true);
            execution.addProperty("allowDirect", true);
            HttpResponse<String> saved = http.send(HttpRequest.newBuilder(uri)
                    .header("Authorization", "Bearer " + store.config.server.web.adminToken)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(config.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, saved.statusCode());
            assertEquals("original-secret", store.config.bot.official.appSecret);
            assertTrue(store.config.commands.execution.presetsEnabled);
            assertTrue(store.config.commands.execution.allowDirect);

            URI keywordUri = URI.create("http://127.0.0.1:" + store.config.server.web.port + "/api/keywords");
            HttpResponse<String> keywordGet = http.send(HttpRequest.newBuilder(keywordUri)
                    .header("Authorization", "Bearer " + store.config.server.web.adminToken).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, keywordGet.statusCode());
            assertFalse(JsonParser.parseString(keywordGet.body()).getAsJsonObject().get("allowGroupAdd").getAsBoolean());
            String keywordBody = """
                    {"allowGroupAdd":true,"adminOnly":true,
                     "rules":[{"keyword":"菜单","match":"contains","reply":"发送 /help"}]}
                    """;
            HttpResponse<String> keywordSaved = http.send(HttpRequest.newBuilder(keywordUri)
                    .header("Authorization", "Bearer " + store.config.server.web.adminToken)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(keywordBody)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, keywordSaved.statusCode());
            assertTrue(java.nio.file.Files.readString(dir.resolve("keywords.yml")).contains("keyword: \"菜单\""));
        }
    }

    @Test void oneBotAndPeerEndpointsAcceptCurrentAndLegacySecretHeaders() throws Exception {
        Store store = new Store(dir);
        try (ServerSocket socket = new ServerSocket(0)) { store.config.server.web.port = socket.getLocalPort(); }
        store.config.server.cluster.secret = "cluster-secret";
        Config.Bot bot = new Config.Bot();
        bot.id = "onebot-main";
        bot.mode = "onebot";
        bot.enabled = true;
        bot.onebot.eventSecret = "ob-secret";
        store.config.bot = bot;
        McsqBotMod mod = new McsqBotMod();
        mod.store = store;
        mod.bridge = new Bridge(store, null, mod);
        HttpClient http = HttpClient.newHttpClient();
        try (WebPanel panel = new WebPanel(mod, store)) {
            URI oneBotUri = URI.create("http://127.0.0.1:" + store.config.server.web.port + "/api/onebot/onebot-main");
            String payload = "{\"post_type\":\"meta_event\"}";
            assertEquals(401, http.send(HttpRequest.newBuilder(oneBotUri)
                    .header("X-MCSQBot-Secret", "wrong")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(204, http.send(HttpRequest.newBuilder(oneBotUri)
                    .header("X-MCSQBot-Secret", "ob-secret")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(204, http.send(HttpRequest.newBuilder(oneBotUri)
                    .header("X-QQHT-Secret", "ob-secret")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            URI peerUri = URI.create("http://127.0.0.1:" + store.config.server.web.port + "/api/peer/message");
            String peerPayload = "{\"id\":\"e1\",\"origin\":\"s2\",\"kind\":\"game\",\"group\":\"\",\"label\":\"S2\",\"author\":\"Steve\",\"content\":\"\",\"hops\":0}";
            assertEquals(204, http.send(HttpRequest.newBuilder(peerUri)
                    .header("X-MCSQBot-Secret", "cluster-secret")
                    .POST(HttpRequest.BodyPublishers.ofString(peerPayload)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(204, http.send(HttpRequest.newBuilder(peerUri)
                    .header("X-QQHT-Secret", "cluster-secret")
                    .POST(HttpRequest.BodyPublishers.ofString(peerPayload)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }
}
