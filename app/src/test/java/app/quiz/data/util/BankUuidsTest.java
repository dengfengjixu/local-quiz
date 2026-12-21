package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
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
    public void newUuid_isRandomAndWellFormed() {
        String first = BankUuids.newUuid();
        String second = BankUuids.newUuid();
        assertNotEquals(first, second);
        assertTrue(first.matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
    }
}
