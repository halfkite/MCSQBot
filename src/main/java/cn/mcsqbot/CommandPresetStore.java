package cn.mcsqbot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/** Persistent QQ group presets for server commands. */
final class CommandPresetStore {
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}_-]{1,32}");
    private static final int MAX_PRESETS = 100;
    private static final int MAX_COMMAND_LENGTH = 512;

    record Preset(String name, String command) { }

    static final class Data {
        List<Preset> presets = new ArrayList<>();
    }

    private final Path file;
    volatile Data data;

    CommandPresetStore(Path file) throws IOException {
        this.file = file;
        if (Files.exists(file)) data = parse(Files.readString(file));
        else {
            data = new Data();
            write(data);
        }
    }

    synchronized void reload() throws IOException {
        data = parse(Files.readString(file));
    }

    synchronized boolean add(String name, String command) throws IOException {
        String presetName = normalizeName(name);
        String normalizedCommand = normalizeCommand(command);
        Data next = copy(data);
        boolean replaced = next.presets.removeIf(preset -> preset.name().equalsIgnoreCase(presetName));
        next.presets.add(new Preset(presetName, normalizedCommand));
        validate(next);
        write(next);
        data = next;
        return replaced;
    }

    synchronized boolean remove(String name) throws IOException {
        String presetName = normalizeName(name);
        Data next = copy(data);
        if (!next.presets.removeIf(preset -> preset.name().equalsIgnoreCase(presetName))) return false;
        write(next);
        data = next;
        return true;
    }

    Preset find(String name) {
        if (name == null) return null;
        return data.presets.stream().filter(preset -> preset.name().equalsIgnoreCase(name.strip()))
                .findFirst().orElse(null);
    }

    List<Preset> list() { return List.copyOf(data.presets); }

    static Data parse(String source) throws IOException {
        try {
            Object rootValue = new Load(LoadSettings.builder().setAllowDuplicateKeys(false).build()).loadFromString(source);
            if (!(rootValue instanceof Map<?, ?> root)) throw new IOException("command-presets.yml root must be a mapping");
            Object presetsValue = root.get("presets");
            if (!(presetsValue instanceof List<?> presets)) throw new IOException("command-presets.yml presets must be a list");
            Data parsed = new Data();
            for (Object value : presets) {
                if (!(value instanceof Map<?, ?> row)) throw new IOException("Invalid command preset");
                parsed.presets.add(new Preset(normalizeName(string(row.get("name"))),
                        normalizeCommand(string(row.get("command")))));
            }
            validate(parsed);
            return parsed;
        } catch (IOException e) { throw e; }
        catch (RuntimeException e) { throw new IOException("Invalid command-presets.yml: " + e.getMessage(), e); }
    }

    static void validate(Data data) throws IOException {
        if (data == null || data.presets == null) throw new IOException("command-presets.yml presets must be a list");
        if (data.presets.size() > MAX_PRESETS) throw new IOException("command-presets.yml supports at most " + MAX_PRESETS + " presets");
        java.util.Set<String> names = new java.util.HashSet<>();
        for (Preset preset : data.presets) {
            if (preset == null) throw new IOException("Invalid command preset");
            try { normalizeName(preset.name()); normalizeCommand(preset.command()); }
            catch (IllegalArgumentException e) { throw new IOException(e.getMessage(), e); }
            if (!names.add(preset.name().toLowerCase(java.util.Locale.ROOT)))
                throw new IOException("Duplicate command preset name: " + preset.name());
        }
    }

    static String normalizeName(String name) {
        String normalized = name == null ? "" : name.strip();
        if (!NAME.matcher(normalized).matches())
            throw new IllegalArgumentException("预设名称只能包含中英文、数字、下划线或连字符，长度为 1 至 32 个字符");
        return normalized;
    }

    static String normalizeCommand(String command) {
        String normalized = command == null ? "" : command.strip();
        while (normalized.startsWith("/")) normalized = normalized.substring(1).stripLeading();
        if (normalized.isBlank()) throw new IllegalArgumentException("具体指令不能为空");
        if (normalized.length() > MAX_COMMAND_LENGTH)
            throw new IllegalArgumentException("具体指令不能超过 " + MAX_COMMAND_LENGTH + " 个字符");
        if (normalized.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("具体指令不能包含换行或控制字符");
        return normalized;
    }

    static String render(Data data) {
        StringBuilder out = new StringBuilder("# MCSQBot 群内服务器指令预设；开关见 config.yml 的 commands.execution\n");
        List<ConfigFile.CommentedLine> lines = new ArrayList<>();
        if (data.presets.isEmpty()) {
            lines.add(new ConfigFile.CommentedLine("presets: []", "使用 /指令预设添加 名称 具体指令添加预设"));
        } else {
            lines.add(new ConfigFile.CommentedLine("presets:", "使用 /指令预设添加 名称 具体指令管理"));
            for (Preset preset : data.presets) {
                lines.add(new ConfigFile.CommentedLine("  - name: " + Store.JSON.toJson(preset.name()), "预设名称；使用 /指令 名称运行"));
                lines.add(new ConfigFile.CommentedLine("    command: " + Store.JSON.toJson(preset.command()), "以服务端控制台权限执行"));
            }
        }
        ConfigFile.appendAligned(out, lines);
        return out.toString();
    }

    private void write(Data next) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, render(next));
        try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Data copy(Data source) {
        Data copy = new Data();
        copy.presets.addAll(source.presets);
        return copy;
    }

    private static String string(Object value) { return value == null ? "" : value.toString(); }
}
