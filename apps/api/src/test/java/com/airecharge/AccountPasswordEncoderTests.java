package com.airecharge;

import com.airecharge.config.AccountPasswordEncoder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccountPasswordEncoderTests {
    @Test void compatibilityReadsLegacyButAlwaysWritesHashes() {
        var compatible = new AccountPasswordEncoder(true);
        var normal = new AccountPasswordEncoder(false);
        String password = "local-fixture";
        assertFalse(normal.matches(password, password));
        assertTrue(compatible.matches(password, password));
        assertTrue(compatible.upgradeEncoding(password));
        String stored = compatible.encode(password);
        assertNotEquals(password, stored);
        assertTrue(normal.matches(password, stored));
        assertFalse(compatible.matches(stored, stored));
        assertFalse(compatible.upgradeEncoding(stored));
    }

    @Test void longPasswordsRetainTheirFullValue() {
        var encoder = new AccountPasswordEncoder(false);
        String prefix = "字".repeat(30);
        String stored = encoder.encode(prefix + "1");
        assertTrue(encoder.matches(prefix + "1", stored));
        assertFalse(encoder.matches(prefix + "2", stored));
    }
}
