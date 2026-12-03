package cn.mcsqbot;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** A single image with one QQ command and its usage on each row. */
final class HelpImage {
    record Row(String usage, String description) { }

    static List<Row> rows(Config config) {
        return rows(config, null);
    }

    static List<Row> rows(Config config, KeywordStore.Data keywords) {
        List<Row> rows = new ArrayList<>();
        String prefix = config.commands.prefix;
        if (config.commands.builtin.help.enabled)
            rows.add(new Row(prefix + config.commands.builtin.help.name, "显示所有可用指令和用法"));
        if (config.commands.builtin.list.enabled)
            rows.add(new Row(prefix + config.commands.builtin.list.name, "查看在线玩家、今日在线时长、TPS 和 MSPT"));
        if (config.whitelist.enabled) {
            rows.add(new Row(prefix + "白名单绑定 <QQ号> <游戏ID>", "记录QQ号、成员标识与游戏账号"));
            if (config.commands.builtin.unbind.enabled)
                rows.add(new Row(prefix + config.commands.builtin.unbind.name + " <游戏ID>", "按游戏ID解绑；非管理员只能解绑自己"));
            if (config.commands.builtin.queryBindings.enabled)
                rows.add(new Row(prefix + config.commands.builtin.queryBindings.name + " [全部]", "留空查自己；管理员查全部表格"));
        }
        if (config.keywords != null && config.keywords.enabled) {
            rows.add(new Row(prefix + "关键词列表", "查看已配置的关键词"));
            if (keywords != null && keywords.allowGroupAdd) {
                rows.add(new Row(prefix + "关键词添加 <关键词> <回复内容>", "新增或覆盖一条包含匹配规则"));
                rows.add(new Row(prefix + "关键词删除 <关键词>", "删除关键词规则"));
            }
        }
        Config.CommandExecution execution = config.commands.execution;
        if (execution != null && execution.enabled && execution.presetsEnabled) {
            String admin = execution.adminOnly ? "仅管理员；" : "";
            rows.add(new Row(prefix + "指令 <预设名称>", admin + "执行已保存的服务端指令"));
            rows.add(new Row(prefix + "指令预设添加 <名称> <指令>", admin + "添加或覆盖指令预设"));
            rows.add(new Row(prefix + "指令预设列表", admin + "查看已保存的预设"));
            rows.add(new Row(prefix + "指令预设删除 <名称>", admin + "删除指令预设"));
        }
        if (execution != null && execution.enabled && execution.allowDirect) {
            String admin = execution.adminOnly ? "仅管理员；" : "";
            rows.add(new Row(prefix + "指令执行 <具体指令>", admin + "直接以服务端控制台权限执行"));
        }
        return rows;
    }

    static byte[] render(Config config) throws IOException {
        return render(config, null);
    }

    static byte[] render(Config config, KeywordStore.Data keywords) throws IOException {
        List<Row> rows = rows(config, keywords);
        int width = 820, height = 130 + rows.size() * 70;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(15, 23, 42)); g.fillRect(0, 0, width, height);
            g.setColor(new Color(59, 130, 246)); g.fillRoundRect(24, 22, width - 48, 72, 18, 18);
            g.setFont(new Font("SansSerif", Font.BOLD, 26)); g.setColor(Color.WHITE);
            g.drawString("MCSQBot · " + config.server.name + " · 指令帮助", 45, 68);
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                int y = 110 + i * 70;
                g.setColor(i % 2 == 0 ? new Color(30, 41, 59) : new Color(38, 52, 72));
                g.fillRoundRect(24, y, width - 48, 62, 12, 12);
                g.setFont(new Font("SansSerif", Font.BOLD, 19)); g.setColor(new Color(147, 197, 253));
                g.drawString(row.usage(), 42, y + 26);
                g.setFont(new Font("SansSerif", Font.PLAIN, 16)); g.setColor(new Color(203, 213, 225));
                g.drawString(row.description(), 42, y + 50);
            }
        } finally { g.dispose(); }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) throw new IOException("PNG encoder unavailable");
        return output.toByteArray();
    }
}
