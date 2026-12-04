package com.ghost.publishing.crypto;

import com.ghost.publishing.config.GhostProps;
import com.ghost.publishing.crypto.CryptoService.Algo;
import com.ghost.publishing.service.SettingsService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CryptoServiceTest {

    /** Настройка алгоритма подменяется без базы данных. */
    static class FakeSettings extends SettingsService {
        String algo = "AES_GCM";
        FakeSettings() { super(null); }
        @Override public String get(String key, String def) { return algo; }
    }

    private final FakeSettings settings = new FakeSettings();
    private final CryptoService crypto = new CryptoService(settings,
            new GhostProps("test-master-key-0123456789-abcdef", "", "", "", "", 0, "", "", "", 0, false, "", "", ""));

    @Test
    void bothAlgorithmsRoundTripIncludingCyrillic() {
        for (Algo a : Algo.values())
            for (String plain : new String[]{"Иван Петров", "+7 (999) 123-45-67", "reader@ghost.pub", "x"}) {
                String enc = crypto.encrypt(plain, a);
                assertTrue(enc.startsWith(a.tag + ":"));
                assertEquals(plain, crypto.decrypt(enc));
            }
    }

    @Test
    void nonceIsRandomSoSamePlaintextGivesDifferentCiphertext() {
        assertNotEquals(crypto.encrypt("same", Algo.AES_GCM), crypto.encrypt("same", Algo.AES_GCM));
        assertNotEquals(crypto.encrypt("same", Algo.CHACHA20), crypto.encrypt("same", Algo.CHACHA20));
    }

    @Test
    void dataEncryptedWithOldAlgorithmStaysReadableAfterSwitch() {
        String old = crypto.encrypt("Мария", Algo.AES_GCM);
        settings.algo = "CHACHA20";
        assertEquals(Algo.CHACHA20, crypto.current());
        assertTrue(crypto.encrypt("новое").startsWith("C1:"));
        assertEquals("Мария", crypto.decrypt(old));
    }

    @Test
    void tamperedCiphertextIsRejected() {
        for (Algo a : Algo.values()) {
            char[] c = crypto.encrypt("secret", a).toCharArray();
            int i = c.length / 2 + 1;                      // середина строки — заведомо значимые биты (в хвосте Base64 есть выравнивание)
            c[i] = c[i] == 'A' ? 'B' : 'A';
            assertThrows(IllegalStateException.class, () -> crypto.decrypt(new String(c)));
        }
    }

    @Test
    void nullEmptyAndPlainValuesPassThrough() {
        assertEquals(null, crypto.encrypt(null));
        assertEquals("", crypto.encrypt(""));
        assertEquals(null, crypto.decrypt(null));
        assertEquals("plain", crypto.decrypt("plain"));
    }

    @Test
    void blindIndexIsStableCaseInsensitiveAndHex() {
        assertEquals(crypto.blindIndex(" Reader@Ghost.PUB "), crypto.blindIndex("reader@ghost.pub"));
        assertNotEquals(crypto.blindIndex("a@ghost.pub"), crypto.blindIndex("b@ghost.pub"));
        assertEquals(64, crypto.blindIndex("a").length());
    }
}
