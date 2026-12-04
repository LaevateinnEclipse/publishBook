package com.ghost.publishing.service;

import com.ghost.publishing.config.GhostProps;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.UUID;

/** Хранение загруженных изображений на диске. Тип определяется по содержимому, имя — случайное. */
@Service
public class FileStorage {
    private static final long MAX = 5L * 1024 * 1024;
    private final Path root;

    public FileStorage(GhostProps props) {
        this.root = Path.of(props.uploadsDir()).toAbsolutePath().normalize();
    }

    public String saveImage(MultipartFile f, String folder) {
        if (f == null || f.isEmpty()) throw new IllegalArgumentException("Выберите файл изображения");
        if (f.getSize() > MAX) throw new IllegalArgumentException("Файл больше 5 МБ");
        try {
            byte[] b = f.getBytes();
            String ext = detect(b);
            if (ext == null) throw new IllegalArgumentException("Допустимы изображения PNG, JPEG, GIF и WEBP");
            Path dir = root.resolve(folder).normalize();
            Files.createDirectories(dir);
            String name = UUID.randomUUID() + "." + ext;
            Files.write(dir.resolve(name), b);
            return folder + "/" + name;
        } catch (IOException e) {
            throw new IllegalArgumentException("Не удалось сохранить файл");
        }
    }

    public byte[] read(String rel) throws IOException {
        Path p = root.resolve(rel).normalize();
        if (!p.startsWith(root) || !Files.isRegularFile(p)) throw new NoSuchFileException(rel);   // защита от path traversal
        return Files.readAllBytes(p);
    }

    public void deleteQuietly(String rel) {
        try {
            Path p = root.resolve(rel).normalize();
            if (p.startsWith(root)) Files.deleteIfExists(p);
        } catch (IOException ignored) { }
    }

    public static String contentType(String rel) {
        String r = rel.toLowerCase();
        if (r.endsWith(".png")) return "image/png";
        if (r.endsWith(".gif")) return "image/gif";
        if (r.endsWith(".webp")) return "image/webp";
        return "image/jpeg";
    }

    private static String detect(byte[] b) {
        if (b.length > 12 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpg";
        if (b.length > 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return "gif";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
        return null;
    }
}
