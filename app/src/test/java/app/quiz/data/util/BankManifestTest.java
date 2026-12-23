package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class BankManifestTest {
    @Test
    public void parsesManifestVersionOneWithUuid() {
        BankManifest m = BankManifest.fromJson("{\"manifest_version\":1,\"name\":\"题库A\","
                + "\"uuid\":\" u-1 \"}");
        assertEquals(Integer.valueOf(1), m.manifestVersion);
        assertEquals("u-1", m.uuid);
        assertEquals("题库A", m.name);
    }

    @Test
    public void flagsLegacyPathAndImagesFields() {
        BankManifest m = BankManifest.fromJson("{\"manifest_version\":1,\"name\":\"题库A\","
                + "\"uuid\":\"u-1\",\"path\":\"other.json\",\"images\":\"pics\"}");
        assertEquals(Integer.valueOf(1), m.manifestVersion);
        assertEquals("u-1", m.uuid);
        assertEquals("题库A", m.name);
        org.junit.Assert.assertTrue(m.hasLegacyPathFields);
    }

    @Test
    public void noLegacyPathFieldsForNewManifest() {
        BankManifest m = BankManifest.fromJson("{\"manifest_version\":1,\"name\":\"题库A\","
                + "\"uuid\":\"u-1\"}");
        org.junit.Assert.assertFalse(m.hasLegacyPathFields);
    }

    @Test
    public void legacySchemaVersionOnlyManifestHasNoVersion() {
        // 只识别 manifest_version，缺少该字段的清单解析失败
        BankManifest m = BankManifest.fromJson("{\"schemaVersion\":1,\"name\":\"题库A\"}");
        assertNull(m.manifestVersion);
        assertEquals("题库A", m.name);
    }

    @Test
    public void nullInputReturnsEmpty() {
        BankManifest m = BankManifest.fromJson(null);
        assertNotNull(m);
        assertNull(m.name);
    }

    @Test
    public void emptyObjectReturnsNullName() {
        BankManifest m = BankManifest.fromJson("{}");
        assertNull(m.name);
    }

    @Test
    public void nameAbsentReturnsNullName() {
        BankManifest m = BankManifest.fromJson("{\"manifest_version\":1}");
        assertNull(m.name);
    }

    @Test
    public void nameWhitespaceIsTrimmed() {
        BankManifest m = BankManifest.fromJson("{\"name\":\"  我的题库  \"}");
        assertEquals("我的题库", m.name);
    }

    @Test
    public void emptyNameFallsBackToNull() {
        BankManifest m = BankManifest.fromJson("{\"name\":\"   \"}");
        assertNull(m.name);
    }

    @Test
    public void malformedJsonReturnsNullName() {
        BankManifest m = BankManifest.fromJson("not-a-json");
        assertNull(m.name);
    }

    @Test
    public void nonObjectJsonReturnsNullName() {
        BankManifest m = BankManifest.fromJson("[1,2,3]");
        assertNull(m.name);
    }

    @Test
    public void nameNotPrimitiveReturnsNullName() {
        BankManifest m = BankManifest.fromJson("{\"name\":[\"a\"]}");
        assertNull(m.name);
    }

    @Test
    public void nameNullReturnsNullName() {
        BankManifest m = BankManifest.fromJson("{\"name\":null}");
        assertNull(m.name);
    }
}
