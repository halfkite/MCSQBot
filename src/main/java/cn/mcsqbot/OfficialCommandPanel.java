package cn.mcsqbot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Manages only the MCSQBot-owned group slash-command panel. */
final class OfficialCommandPanel {
    private static final String BASE = "https://api.bot.qq.com/v2/panels";
    private static final String REMARK = "mcsqbot:commands:v1:group";
    private static final String LEGACY_REMARK = "qqht:commands:v1:group";

    private OfficialCommandPanel() { }

    static void sync(Config.Bot bot, Config config, HttpClient client, String token) throws Exception {
        sync(bot, config, null, client, token, BASE);
    }

    static void sync(Config.Bot bot, Config config, KeywordStore.Data keywords,
                     HttpClient client, String token) throws Exception {
        sync(bot, config, keywords, client, token, BASE);
    }

    static void sync(Config.Bot bot, Config config, HttpClient client, String token, String base) throws Exception {
        sync(bot, config, null, client, token, base);
    }

    static void sync(Config.Bot bot, Config config, KeywordStore.Data keywords,
                     HttpClient client, String token, String base) throws Exception {
        Config.Commands commands = config.commands;
        if (commands.registerOfficial && !"/".equals(commands.prefix))
            throw new IllegalArgumentException("官方 QQ 指令面板要求 commands.prefix 为 /");

        java.util.List<String> managedIds = new java.util.ArrayList<>();
        JsonObject managedPanel = null;
        String cursor = "";
        java.util.Set<String> seenCursors = new java.util.HashSet<>();
        do {
            String url = base + "?scope=group&limit=50" + (cursor.isBlank() ? "" : "&cursor=" + encode(cursor));
            JsonObject listing = request(client, bot, token, "GET", url, null);
            JsonObject data = object(listing, "data") == null ? listing : object(listing, "data");
            JsonArray records = array(data, "records");
            if (records == null) records = array(data, "panels");
            if (records == null) records = array(data, "data");
            if (records == null) throw new IOException("QQ panel list has no records: " + listing);
            for (JsonElement element : records) {
                if (!element.isJsonObject()) continue;
                JsonObject item = element.getAsJsonObject();
                String id = value(item, "panel_id");
                if (id.isBlank()) id = value(item, "id");
                if (id.isBlank()) continue;
                JsonObject panel = object(item, "panel") == null ? item : object(item, "panel");
                if (value(panel, "remark").isBlank() || array(panel, "items") == null) {
                    JsonObject detail = request(client, bot, token, "GET", base + "/" + encode(id), null);
                    JsonObject details = object(detail, "data") == null ? detail : object(detail, "data");
                    panel = object(details, "panel") == null ? details : object(details, "panel");
                }
                String remark = value(panel, "remark");
                if (REMARK.equals(remark) || LEGACY_REMARK.equals(remark) || isLegacyQqhtPanel(panel)) {
                    // Adopt current, legacy QQHT remark, or pre-remark five-command panels so upgrades do not duplicate.
                    managedIds.add(id);
                    if (managedPanel == null) managedPanel = panel;
                }
            }
            String next = value(data, "next_cursor");
            if (next.isBlank() || next.equals(cursor) || !seenCursors.add(next)) break;
            cursor = next;
        } while (true);

        if (!commands.registerOfficial) {
            for (String id : managedIds) request(client, bot, token, "DELETE", base + "/" + encode(id), null);
            return;
        }

        JsonArray items = items(config, keywords);
        if (items.isEmpty()) {
            for (String id : managedIds) request(client, bot, token, "DELETE", base + "/" + encode(id), null);
            return;
        }
        JsonObject panel = new JsonObject();
        panel.add("items", items);
        panel.addProperty("remark", REMARK);
        JsonObject body = new JsonObject();
        body.add("panel", panel);
        if (managedIds.isEmpty()) {
            body.addProperty("scope", "group");
            body.addProperty("target_type", "all");
            JsonObject created = request(client, bot, token, "POST", base, body);
            JsonObject createdData = object(created, "data") == null ? created : object(created, "data");
            String id = value(createdData, "panel_id");
            if (id.isBlank()) throw new IOException("QQ panel created without panel_id: " + created);
            verify(client, bot, token, base, id, items);
        } else {
            String primary = managedIds.getFirst();
            if (array(managedPanel, "items") == null) {
                JsonObject detail = request(client, bot, token, "GET", base + "/" + encode(primary), null);
                JsonObject details = object(detail, "data") == null ? detail : object(detail, "data");
                managedPanel = object(details, "panel") == null ? details : object(details, "panel");
            }
            if (!REMARK.equals(value(managedPanel, "remark")) || needsCorrection(items, array(managedPanel, "items")))
                request(client, bot, token, "PUT", base + "/" + encode(primary), body);
            verify(client, bot, token, base, primary, items);
            for (int i = 1; i < managedIds.size(); i++)
                request(client, bot, token, "DELETE", base + "/" + encode(managedIds.get(i)), null);
        }
    }

    private static void verify(HttpClient client, Config.Bot bot, String token, String base,
                               String id, JsonArray expected) throws IOException, InterruptedException {
        JsonObject detail = request(client, bot, token, "GET", base + "/" + encode(id), null);
        JsonObject data = object(detail, "data") == null ? detail : object(detail, "data");
        JsonObject panel = object(data, "panel") == null ? data : object(data, "panel");
        if (!REMARK.equals(value(panel, "remark")) || needsCorrection(expected, array(panel, "items")))
            throw new IOException("QQ panel " + id + " differs after synchronization");
    }

    static boolean needsCorrection(JsonArray expected, JsonArray actual) {
        if (actual == null || expected.size() != actual.size()) return true;
        for (int i = 0; i < expected.size(); i++) {
            if (!expected.get(i).isJsonObject() || !actual.get(i).isJsonObject()) return true;
            JsonObject wanted = expected.get(i).getAsJsonObject();
            JsonObject present = actual.get(i).getAsJsonObject();
            if (!value(wanted, "name").equals(value(present, "name"))
                    || !value(wanted, "desc").equals(value(present, "desc"))
                    || !value(wanted, "type").equals(value(present, "type"))
                    || !value(wanted, "link").equals(value(present, "link"))
                    || bool(wanted, "only_admin") != bool(present, "only_admin")) return true;
        }
        return false;
    }

    private static boolean bool(JsonObject source, String key) {
        return source != null && source.has(key) && !source.get(key).isJsonNull()
                && source.get(key).getAsBoolean();
    }

    static boolean isLegacyQqhtPanel(JsonObject panel) {
        JsonArray items = array(panel, "items");
        if (items == null || items.size() != 5) return false;
        java.util.Set<String> names = new java.util.HashSet<>();
        for (JsonElement element : items) {
            if (!element.isJsonObject()) return false;
            JsonObject item = element.getAsJsonObject();
            String name = value(item, "name").replaceFirst("^/", "");
            names.add(name);
            String description = value(item, "desc");
            if ("绑群".equals(name) && !"用口令绑定此群".equals(description)) return false;
            if ("绑管理".equals(name) && !"用口令绑定管理员".equals(description)) return false;
            if ("绑定".equals(name) && !"绑定 Minecraft 游戏账号".equals(description)) return false;
            if ("解绑".equals(name) && !"解除 Minecraft 游戏账号绑定".equals(description)) return false;
        }
        return names.equals(java.util.Set.of("绑群", "绑管理", "list", "绑定", "解绑"));
    }

    static JsonArray items(Config config) {
        return items(config, null);
    }

    static JsonArray items(Config config, KeywordStore.Data keywords) {
        Config.Commands commands = config.commands;
        JsonArray items = new JsonArray();
        if (commands.builtin.help.enabled) items.add(item(commands.builtin.help.name, "查看指令用法图片", false));
        items.add(item("绑定群", "用群号和口令绑定此群", false));
        items.add(item("绑定群管理", "用QQ号和口令绑定管理", false));
        if (commands.builtin.list.enabled) items.add(item(commands.builtin.list.name, "查询在线玩家、TPS 和 MSPT", commands.adminOnly));
        if (config.whitelist.enabled) {
            items.add(item("白名单绑定", "输入QQ号和游戏ID绑定", false));
            if (commands.builtin.unbind.enabled) items.add(item(commands.builtin.unbind.name, "解除游戏账号绑定", false));
            if (commands.builtin.queryBindings.enabled) items.add(item(commands.builtin.queryBindings.name, "查询绑定；全部需管理员", false));
        }
        if (config.keywords != null && config.keywords.enabled) {
            items.add(item("关键词列表", "查看已配置的关键词", false));
            if (keywords != null && keywords.allowGroupAdd) {
                items.add(item("关键词添加", "添加关键词和回复内容", false));
                items.add(item("关键词删除", "删除指定关键词", false));
            }
        }
        Config.CommandExecution execution = commands.execution;
        if (execution != null && execution.enabled && execution.presetsEnabled) {
            items.add(item("指令", "执行已保存的服务端指令", execution.adminOnly));
            items.add(item("指令预设添加", "添加或更新指令预设", execution.adminOnly));
            items.add(item("指令预设列表", "查看指令预设", execution.adminOnly));
            items.add(item("指令预设删除", "删除指令预设", execution.adminOnly));
        }
        if (execution != null && execution.enabled && execution.allowDirect)
            items.add(item("指令执行", "直接执行服务端指令", execution.adminOnly));
        return items;
    }

    private static JsonObject item(String name, String description, boolean adminOnly) {
        if (displayWidth(name) > 14 || displayWidth(description) > 30)
            throw new IllegalArgumentException("QQ command panel name or description is too wide");
        JsonObject item = new JsonObject();
        item.addProperty("type", "command");
        item.addProperty("name", name);
        item.addProperty("desc", description);
        item.addProperty("only_admin", adminOnly);
        return item;
    }

    private static int displayWidth(String value) {
        return value.codePoints().map(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN ? 2 : 1).sum();
    }

    private static JsonObject request(HttpClient client, Config.Bot bot, String token, String method,
                                      String url, JsonObject body) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "QQBot " + token)
                .header("X-Union-Appid", bot.official.appId)
                .header("Content-Type", "application/json");
        if ("GET".equals(method)) builder.GET();
        else if ("DELETE".equals(method)) builder.DELETE();
        else builder.method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2)
            throw new IOException("QQ panel " + method + " returned HTTP " + response.statusCode() + ": " + response.body());
        JsonObject result = JsonParser.parseString(response.body().isBlank() ? "{}" : response.body()).getAsJsonObject();
        JsonElement code = result.has("err_code") ? result.get("err_code") : result.get("code");
        if (code != null && !code.isJsonNull() && !"0".equals(code.getAsString()))
            throw new IOException("QQ panel " + method + " returned error: " + result);
        return result;
    }

    private static String encode(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"); }
    private static String value(JsonObject object, String key) {
        return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }
    private static JsonObject object(JsonObject source, String key) {
        return source != null && source.has(key) && source.get(key).isJsonObject() ? source.getAsJsonObject(key) : null;
    }
    private static JsonArray array(JsonObject source, String key) {
        return source != null && source.has(key) && source.get(key).isJsonArray() ? source.getAsJsonArray(key) : null;
    }
}
