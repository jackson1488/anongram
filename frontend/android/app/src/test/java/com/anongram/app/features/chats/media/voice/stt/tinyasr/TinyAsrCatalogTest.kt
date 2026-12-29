package com.anongram.app.features.chats.media.voice.stt.tinyasr

import org.junit.Assert.*
import org.junit.Test

class TinyAsrCatalogTest {
    @Test
    fun catalogUsesPinnedHashesAndBoundedKnownFiles() {
        assertEquals(41, TinyAsrCatalog.packs.size)
        assertEquals(TinyAsrCatalog.packs.size, TinyAsrCatalog.packs.map { it.filename }.distinct().size)
        TinyAsrCatalog.packs.forEach {
            assertTrue(it.filename.matches(Regex("[A-Za-z0-9_.-]+\\.gz")))
            assertTrue(it.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(it.bytes in 1L..64_000_000L)
            assertTrue(it.url.startsWith("https://github.com/jackson1488/anongram-assets/releases/download/tinyasr-v1/"))
        }
    }

    @Test
    fun everyOfferedDecoderLanguageResolvesToOneModelPack() {
        assertTrue(TinyAsrAssets.languages.size >= 75)
        TinyAsrAssets.languages.forEach { code ->
            assertEquals(code, TinyAsrAssets.normalizeLanguage(code))
            assertNotNull(TinyAsrCatalog.packFor(code))
        }
        assertEquals("en-ru-uk.tzf.gz", TinyAsrCatalog.packFor("en")?.filename)
        assertEquals("en-ru-uk.tzf.gz", TinyAsrCatalog.packFor("ru")?.filename)
        assertEquals("kk-ky.tzf.gz", TinyAsrCatalog.packFor("ky")?.filename)
        assertEquals("zh.tzf.gz", TinyAsrCatalog.packFor("zh-Hant")?.filename)
    }

    @Test
    fun normalizeDetectorAndDeviceLanguageAliases() {
        assertEquals("ru", TinyAsrAssets.normalizeLanguage("ru-RU"))
        assertEquals("ky", TinyAsrAssets.normalizeLanguage("ky-KG"))
        assertEquals("no-Bokmål", TinyAsrAssets.normalizeLanguage("nb"))
        assertEquals("no-Nynorsk", TinyAsrAssets.normalizeLanguage("nn"))
        assertEquals("ku-Sorani", TinyAsrAssets.normalizeLanguage("ckb"))
        assertEquals("ku-Kurmanji", TinyAsrAssets.normalizeLanguage("kmr"))
        assertEquals("zh-Hant", TinyAsrAssets.normalizeLanguage("zh-TW"))
        assertEquals("sr_latn", TinyAsrAssets.normalizeLanguage("sr-Latn"))
        assertNull(TinyAsrAssets.normalizeLanguage("unknown"))
    }
}
