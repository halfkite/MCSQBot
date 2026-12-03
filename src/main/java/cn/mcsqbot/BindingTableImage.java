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

/** Paginated image table for the administrator's complete whitelist query. */
final class BindingTableImage {
    private static final int PAGE_SIZE = 18;
    private static final int WIDTH = 1460;

    private BindingTableImage() { }

    static List<byte[]> renderPages(String serverName, List<Store.Binding> bindings) throws IOException {
        int pages = Math.max(1, (bindings.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        List<byte[]> images = new ArrayList<>(pages);
        for (int page = 0; page < pages; page++) {
            int from = page * PAGE_SIZE;
            images.add(render(serverName, bindings.subList(from, Math.min(bindings.size(), from + PAGE_SIZE)),
                    bindings.size(), page + 1, pages));
        }
        return images;
    }

    private static byte[] render(String serverName, List<Store.Binding> rows, int total, int page, int pages) throws IOException {
        int height = 165 + Math.max(1, rows.size()) * 43 + 40;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(15, 23, 42)); g.fillRect(0, 0, WIDTH, height);
            g.setColor(new Color(37, 99, 235)); g.fillRoundRect(24, 20, WIDTH - 48, 72, 16, 16);
            g.setColor(Color.WHITE); g.setFont(new Font("SansSerif", Font.BOLD, 25));
            g.drawString(serverName + " · 白名单绑定表", 46, 65);
            g.setFont(new Font("SansSerif", Font.BOLD, 16)); g.setColor(new Color(147, 197, 253));
            g.drawString("机器人", 42, 128); g.drawString("QQ 号", 168, 128);
            g.drawString("QQ 标识", 324, 128); g.drawString("游戏 ID", 755, 128);
            g.drawString("游戏 UUID", 940, 128);
            if (rows.isEmpty()) {
                g.setColor(Color.LIGHT_GRAY); g.drawString("暂无绑定记录", 42, 174);
            }
            for (int i = 0; i < rows.size(); i++) {
                Store.Binding row = rows.get(i);
                int y = 143 + i * 43;
                g.setColor(i % 2 == 0 ? new Color(30, 41, 59) : new Color(38, 52, 72));
                g.fillRoundRect(24, y, WIDTH - 48, 39, 8, 8);
                g.setColor(new Color(230, 238, 251)); g.setFont(new Font("SansSerif", Font.PLAIN, 15));
                g.drawString(fit(g, row.provider(), 110), 42, y + 26);
                g.drawString(fit(g, row.qqNumber(), 138), 168, y + 26);
                g.drawString(fit(g, row.qqId(), 410), 324, y + 26);
                g.drawString(fit(g, row.gameName(), 165), 755, y + 26);
                g.drawString(row.uuid(), 940, y + 26);
            }
            g.setColor(new Color(160, 177, 202)); g.setFont(new Font("SansSerif", Font.PLAIN, 14));
            g.drawString("共 " + total + " 条 · 第 " + page + " / " + pages + " 页", 32, height - 22);
        } finally { g.dispose(); }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) throw new IOException("PNG encoder unavailable");
        return output.toByteArray();
    }

    private static String fit(Graphics2D g, String value, int maxWidth) {
        String result = value == null ? "" : value;
        while (!result.isEmpty() && g.getFontMetrics().stringWidth(result) > maxWidth)
            result = result.substring(0, result.length() - 1);
        return result.equals(value) ? result : result + "…";
    }
}
