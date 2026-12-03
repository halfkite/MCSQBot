package cn.mcsqbot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

/** Accumulates today's play time, including sessions crossing midnight. */
final class OnlineTimeTracker {
    private record DailyRecord(String date, Map<String, Long> millis) { }

    private final Path file;
    private final ZoneId zone = ZoneId.systemDefault();
    private LocalDate date;
    private final Map<String, Long> totals = new HashMap<>();
    private final Map<String, Long> activeSince = new HashMap<>();

    OnlineTimeTracker(Path file) throws IOException {
        this.file = file;
        date = LocalDate.now(zone);
        if (!Files.exists(file)) return;
        try {
            DailyRecord saved = Store.JSON.fromJson(Files.readString(file), DailyRecord.class);
            if (saved != null && date.toString().equals(saved.date()) && saved.millis() != null)
                totals.putAll(saved.millis());
        } catch (RuntimeException e) {
            throw new IOException("Invalid online-times.json", e);
        }
    }

    synchronized void joined(String uuid) {
        long now = System.currentTimeMillis();
        rollDay(now);
        activeSince.putIfAbsent(uuid, now);
    }

    synchronized void left(String uuid) throws IOException {
        long now = System.currentTimeMillis();
        rollDay(now);
        Long start = activeSince.remove(uuid);
        if (start == null) return;
        totals.merge(uuid, Math.max(0L, now - start), Long::sum);
        save();
    }

    synchronized long todayMillis(String uuid) {
        long now = System.currentTimeMillis();
        rollDay(now);
        return totals.getOrDefault(uuid, 0L) + Math.max(0L, now - activeSince.getOrDefault(uuid, now));
    }

    synchronized void checkpoint() throws IOException {
        long now = System.currentTimeMillis();
        rollDay(now);
        for (Map.Entry<String, Long> entry : activeSince.entrySet()) {
            totals.merge(entry.getKey(), Math.max(0L, now - entry.getValue()), Long::sum);
            entry.setValue(now);
        }
        save();
    }

    private void rollDay(long now) {
        LocalDate today = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(now), zone);
        if (today.equals(date)) return;
        date = today;
        totals.clear();
        long midnight = today.atStartOfDay(zone).toInstant().toEpochMilli();
        activeSince.replaceAll((uuid, start) -> midnight);
    }

    private void save() throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, Store.JSON.toJson(new DailyRecord(date.toString(), Map.copyOf(totals))), StandardCharsets.UTF_8);
        try { Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
    }
}
