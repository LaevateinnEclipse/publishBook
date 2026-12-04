package com.ghost.publishing.service;

import com.ghost.publishing.config.GhostProps;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Резервное копирование через pg_dump (custom-формат) и восстановление через pg_restore. */
@Service
public class BackupService {
    public record BackupFile(String name, long size, LocalDateTime modified) {}

    private static final Pattern NAME = Pattern.compile("ghost_\\d{8}_\\d{6}\\.dump");
    private final GhostProps props;
    private final EventService events;
    private final Path dir;

    public BackupService(GhostProps props, EventService events) {
        this.props = props;
        this.events = events;
        this.dir = Path.of(props.backupDir()).toAbsolutePath();
    }

    public List<BackupFile> list() {
        List<BackupFile> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(p -> NAME.matcher(p.getFileName().toString()).matches()).forEach(p -> {
                try {
                    out.add(new BackupFile(p.getFileName().toString(), Files.size(p),
                            LocalDateTime.ofInstant(Files.getLastModifiedTime(p).toInstant(), ZoneId.systemDefault())));
                } catch (IOException ignored) { }
            });
        } catch (IOException ignored) { }
        out.sort(Comparator.comparing(BackupFile::modified).reversed());
        return out;
    }

    public String create(String actor) {
        String name = "ghost_" + DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").format(LocalDateTime.now()) + ".dump";
        try {
            Files.createDirectories(dir);
            run(List.of(bin("pg_dump"), "-h", props.dbHost(), "-p", String.valueOf(props.dbPort()), "-U", props.dbUser(),
                    "-Fc", "-f", dir.resolve(name).toString(), props.dbName()));
            events.log("INFO", "backup", "Создана резервная копия " + name, actor, null);
            return name;
        } catch (Exception e) {
            events.log("ERROR", "backup", "Ошибка резервного копирования: " + e.getMessage(), actor, null);
            throw new IllegalArgumentException("Резервная копия не создана: " + e.getMessage());
        }
    }

    public void restore(String name, String actor) {
        if (!NAME.matcher(name).matches() || !Files.isRegularFile(dir.resolve(name)))   // защита от path traversal
            throw new IllegalArgumentException("Файл копии не найден");
        try {
            events.log("WARN", "backup", "Запущено восстановление из " + name, actor, null);
            run(List.of(bin("pg_restore"), "-h", props.dbHost(), "-p", String.valueOf(props.dbPort()), "-U", props.dbUser(),
                    "-d", props.dbName(), "--clean", "--if-exists", "--no-owner", dir.resolve(name).toString()));
            events.log("INFO", "backup", "База восстановлена из " + name, actor, null);
        } catch (Exception e) {
            events.log("ERROR", "backup", "Ошибка восстановления из " + name + ": " + e.getMessage(), actor, null);
            throw new IllegalArgumentException("Восстановление не выполнено: " + e.getMessage());
        }
    }

    /** Ночной полный бэкап + удаление копий старше backup-keep-days. */
    @Scheduled(cron = "0 0 2 * * *")
    public void nightly() {
        try {
            create("scheduler");
            prune();
        } catch (RuntimeException ignored) { /* уже записано в system_events */ }
    }

    public void prune() {
        Instant cut = Instant.now().minusSeconds(props.backupKeepDays() * 86400L);
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(p -> NAME.matcher(p.getFileName().toString()).matches()).forEach(p -> {
                try {
                    if (Files.getLastModifiedTime(p).toInstant().isBefore(cut)) Files.delete(p);
                } catch (IOException ignored) { }
            });
        } catch (IOException ignored) { }
    }

    private String bin(String tool) {
        String d = props.pgBin();
        return (d == null || d.isBlank()) ? tool : Path.of(d, tool).toString();
    }

    private void run(List<String> cmd) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("PGPASSWORD", props.dbPassword());
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        if (!p.waitFor(10, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new IOException("превышено время ожидания");
        }
        if (p.exitValue() != 0) throw new IOException(out.isBlank() ? "код выхода " + p.exitValue() : out.strip());
    }
}
