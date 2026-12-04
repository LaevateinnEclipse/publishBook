package com.ghost.publishing.crypto;

import com.ghost.publishing.config.GhostProps;
import com.ghost.publishing.service.SettingsService;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * Шифрование персональных данных. Два алгоритма на выбор администратора:
 *  A1 — AES-256-GCM, C1 — ChaCha20-Poly1305 (оба с аутентификацией, случайный nonce 96 бит).
 * Формат хранения: "<тег>:" + base64(nonce || шифртекст). Тег позволяет расшифровать старые данные
 * после смены алгоритма. Хеширование: пароли — bcrypt (см. SecurityConfig),
 * поиск по почте — HMAC-SHA256 («слепой индекс»), чтобы не хранить почту открытым текстом.
 */
@Service
public class CryptoService {

    public enum Algo {
        AES_GCM("A1", "AES-256-GCM", "AES"),
        CHACHA20("C1", "ChaCha20-Poly1305", "ChaCha20");

        public final String tag;
        public final String title;
        final String keyAlg;

        Algo(String tag, String title, String keyAlg) {
            this.tag = tag;
            this.title = title;
            this.keyAlg = keyAlg;
        }

        public String getTag() { return tag; }
        public String getTitle() { return title; }

        public static Algo ofTag(String tag) {
            for (Algo a : values()) if (a.tag.equals(tag)) return a;
            return null;
        }
    }

    private static final int NONCE_LEN = 12;
    private static final SecureRandom RND = new SecureRandom();

    private final SettingsService settings;
    private final byte[] master;
    private final Map<Algo, SecretKeySpec> keys = new EnumMap<>(Algo.class);
    private final byte[] indexKey;

    public CryptoService(SettingsService settings, GhostProps props) {
        this.settings = settings;
        this.master = props.masterKey().getBytes(StandardCharsets.UTF_8);
        if (master.length < 24) throw new IllegalStateException("ghost.master-key должен быть не короче 24 символов");
        for (Algo a : Algo.values()) keys.put(a, new SecretKeySpec(hmac("enc:" + a.name()), a.keyAlg));
        this.indexKey = hmac("email-index");
    }

    private byte[] hmac(String label) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(master, "HmacSHA256"));
            return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public Algo current() {
        try {
            return Algo.valueOf(settings.get("crypto.algorithm", Algo.AES_GCM.name()));
        } catch (IllegalArgumentException e) {
            return Algo.AES_GCM;
        }
    }

    public String encrypt(String plain) {
        return encrypt(plain, current());
    }

    public String encrypt(String plain, Algo algo) {
        if (plain == null || plain.isEmpty()) return plain;
        try {
            byte[] nonce = new byte[NONCE_LEN];
            RND.nextBytes(nonce);
            byte[] ct = cipher(algo, Cipher.ENCRYPT_MODE, nonce).doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[nonce.length + ct.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(ct, 0, out, nonce.length, ct.length);
            return algo.tag + ":" + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Ошибка шифрования", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null || stored.length() < 4 || stored.charAt(2) != ':') return stored;
        Algo a = Algo.ofTag(stored.substring(0, 2));
        if (a == null) return stored;
        try {
            byte[] raw = Base64.getDecoder().decode(stored.substring(3));
            byte[] nonce = Arrays.copyOfRange(raw, 0, NONCE_LEN);
            byte[] ct = Arrays.copyOfRange(raw, NONCE_LEN, raw.length);
            return new String(cipher(a, Cipher.DECRYPT_MODE, nonce).doFinal(ct), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Не удалось расшифровать данные (неверный ключ или повреждение)", e);
        }
    }

    /** Слепой индекс для поиска пользователя по почте. */
    public String blindIndex(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(indexKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.trim().toLowerCase().getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private Cipher cipher(Algo a, int mode, byte[] nonce) throws GeneralSecurityException {
        Cipher c;
        if (a == Algo.AES_GCM) {
            c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, keys.get(a), new GCMParameterSpec(128, nonce));
        } else {
            c = Cipher.getInstance("ChaCha20-Poly1305");
            c.init(mode, keys.get(a), new IvParameterSpec(nonce));
        }
        return c;
    }
}
