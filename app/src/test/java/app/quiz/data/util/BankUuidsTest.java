package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BankUuidsTest {
    @Test
    public void normalize_trimsAndTreatsBlankAsNull() {
        assertNull(BankUuids.normalize(null));
        assertNull(BankUuids.normalize(""));
        assertNull(BankUuids.normalize("   "));
        assertEquals("abc-123", BankUuids.normalize("  abc-123  "));
    }

    @Test
    public void isValidUuidV4_acceptsCanonicalAndUppercaseTrimmed() {
        assertTrue(BankUuids.isValidUuidV4("3f8a1c2e-6b4d-4f7a-9e21-7c5d0a9b3e64"));
        assertTrue(BankUuids.isValidUuidV4("  3F8A1C2E-6B4D-4F7A-9E21-7C5D0A9B3E64  "));
    }

    @Test
    public void isValidUuidV4_rejectsBlankMalformedOtherVersionAndBadVariant() {
        assertFalse(BankUuids.isValidUuidV4(null));
        assertFalse(BankUuids.isValidUuidV4(""));
        assertFalse(BankUuids.isValidUuidV4("   "));
        assertFalse(BankUuids.isValidUuidV4("u-1"));
        assertFalse(BankUuids.isValidUuidV4("3f8a1c2e6b4d4f7a9e217c5d0a9b3e64"));
        // 版本位为 1（v1）而非 4
        assertFalse(BankUuids.isValidUuidV4("00000000-0000-1000-8000-000000000001"));
        // 变体位为 c（二进制 110x）而非 8/9/a/b
        assertFalse(BankUuids.isValidUuidV4("00000000-0000-4000-c000-000000000001"));
    }

    @Test
    public void requireUuidV4_canonicalizesToLowercase() {
        assertEquals("3f8a1c2e-6b4d-4f7a-9e21-7c5d0a9b3e64",
                BankUuids.requireUuidV4("  3F8A1C2E-6B4D-4F7A-9E21-7C5D0A9B3E64 "));
    }

    @Test(expected = IllegalArgumentException.class)
    public void requireUuidV4_rejectsNonCanonical() {
        BankUuids.requireUuidV4("u-1");
    }

    @Test
    public void newUuid_isRandomAndWellFormed() {
        String first = BankUuids.newUuid();
        String second = BankUuids.newUuid();
        assertNotEquals(first, second);
        assertTrue(first.matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
    }
}
