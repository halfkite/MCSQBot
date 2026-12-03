package cn.mcsqbot;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Creates a compact PNG card without requiring a graphical desktop. */
final class OnlineListImage {
    record Player(String name, boolean fake, long todayMillis) { }
    record Stats(double mspt, double tps) {
        static Stats from(long averageTickNanos, float targetTps) {
            if (averageTickNanos <= 0 || !Float.isFinite(targetTps) || targetTps <= 0)
                return new Stats(Double.NaN, Double.NaN);
            double mspt = averageTickNanos / 1_000_000d;
            return new Stats(mspt, Math.min(targetTps, 1000d / mspt));
        }
    }
    private static final int PAGE_SIZE = 20;
    private static final int WIDTH = 760;
    private static final Color BACKGROUND = new Color(15, 23, 42);
    private static final Color TEXT = new Color(233, 240, 251);
    private static final Color MUTED = new Color(153, 172, 198);

    private OnlineListImage() { }

    static List<byte[]> renderPages(String serverName, List<Player> players, Stats stats) throws IOException {
        List<Player> sorted = new ArrayList<>(players);
        sorted.sort(Comparator.comparing(Player::fake).thenComparing(Player::name, String.CASE_INSENSITIVE_ORDER));
        int pages = Math.max(1, (sorted.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        List<byte[]> images = new ArrayList<>(pages);
        for (int page = 0; page < pages; page++) {
            int from = page * PAGE_SIZE;
            images.add(render(serverName, sorted.subList(from, Math.min(sorted.size(), from + PAGE_SIZE)),
                    sorted.stream().filter(player -> !player.fake()).count(), sorted.size(), stats, page + 1, pages));
        }
        return images;
    }

    private static byte[] render(String serverName, List<Player> pagePlayers, long realTotal, int total,
                                 Stats stats, int page, int pages) throws IOException {
        long realOnPage = pagePlayers.stream().filter(player -> !player.fake()).count();
        long fakeOnPage = pagePlayers.size() - realOnPage;
        int sections = (realOnPage > 0 ? 1 : 0) + (fakeOnPage > 0 ? 1 : 0);
        int height = 170 + sections * 44 + Math.max(1, pagePlayers.size()) * 46 + 55;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(BACKGROUND);
            g.fillRect(0, 0, WIDTH, height);
            g.setColor(new Color(37, 99, 235));
            g.fillRoundRect(28, 28, WIDTH - 56, 125, 22, 22);
            g.setFont(new Font("SansSerif", Font.BOLD, 28));
            g.setColor(Color.WHITE);
            g.drawString(fit(g, serverName + " · 在线玩家", WIDTH - 100), 52, 70);
            g.setFont(new Font("SansSerif", Font.PLAIN, 16));
            g.drawString("真人 " + realTotal + "  ·  假人 " + (total - realTotal) + "  ·  总计 " + total, 52, 103);
            g.drawString(stats == null || !Double.isFinite(stats.mspt())
                    ? "TPS / MSPT：统计中"
                    : String.format(java.util.Locale.ROOT, "TPS %.1f  ·  MSPT %.1f ms", stats.tps(), stats.mspt()),
                    52, 129);

            int y = 180;
            if (pagePlayers.isEmpty()) {
                g.setColor(MUTED);
                g.setFont(new Font("SansSerif", Font.PLAIN, 20));
                g.drawString("当前没有在线玩家", 52, y + 25);
                y += 46;
            } else {
                if (realOnPage > 0) y = section(g, pagePlayers, false, y);
                if (fakeOnPage > 0) y = section(g, pagePlayers, true, y);
            }
            g.setFont(new Font("SansSerif", Font.PLAIN, 14));
            g.setColor(MUTED);
            g.drawString("当天在线时长 · 服务端本地时间 " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
                    42, height - 28);
            g.drawString(page + " / " + pages, WIDTH - 90, height - 28);
        } finally { g.dispose(); }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) throw new IOException("PNG encoder unavailable");
        return bytes.toByteArray();
    }

    private static int section(Graphics2D g, List<Player> players, boolean fake, int y) {
        g.setFont(new Font("SansSerif", Font.BOLD, 18));
        g.setColor(fake ? new Color(251, 191, 36) : new Color(74, 222, 128));
        g.drawString(fake ? "假人" : "真人", 42, y + 23);
        y += 44;
        int row = 0;
        for (Player player : players) {
            if (player.fake() != fake) continue;
            g.setColor(row++ % 2 == 0 ? new Color(30, 41, 59) : new Color(37, 50, 70));
            g.fillRoundRect(34, y, WIDTH - 68, 40, 10, 10);
            g.setFont(new Font("SansSerif", Font.PLAIN, 17));
            g.setColor(TEXT);
            g.drawString(fit(g, player.name(), 450), 48, y + 27);
            String duration = duration(player.todayMillis());
            g.setColor(MUTED);
            g.drawString(duration, WIDTH - 48 - g.getFontMetrics().stringWidth(duration), y + 27);
            y += 46;
        }
        return y;
    }

    private static String duration(long millis) {
        long minutes = Math.max(0, millis) / 60_000;
        if (minutes == 0) return "不足 1 分钟";
        long hours = minutes / 60;
        return hours == 0 ? minutes + " 分钟" : hours + " 小时 " + (minutes % 60) + " 分钟";
    }

    private static String fit(Graphics2D g, String value, int maxWidth) {
        String text = value == null ? "" : value;
        FontMetrics metrics = g.getFontMetrics();
        if (metrics.stringWidth(text) <= maxWidth) return text;
        while (!text.isEmpty() && metrics.stringWidth(text + "…") > maxWidth)
            text = text.substring(0, text.offsetByCodePoints(0, text.codePointCount(0, text.length()) - 1));
        return text + "…";
    }
}
