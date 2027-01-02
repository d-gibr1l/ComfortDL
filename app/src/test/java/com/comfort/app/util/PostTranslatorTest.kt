package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class PostTranslatorTest {

    @Test
    fun splitAuthorPrefix_preservesHandlePrefix() {
        val (prefix, body) = PostTranslator.splitAuthorPrefix("@elonmusk - こんにちは世界")
        assertEquals("@elonmusk - ", prefix)
        assertEquals("こんにちは世界", body)
    }

    @Test
    fun splitAuthorPrefix_doesNotSplitHyphenatedForeignCaptions() {
        val (prefix, body) = PostTranslator.splitAuthorPrefix("速報 - 東京で大雪が降りました")
        assertEquals("", prefix)
        assertEquals("速報 - 東京で大雪が降りました", body)

        val (prefix2, body2) = PostTranslator.splitAuthorPrefix("@not a handle - テスト")
        assertEquals("", prefix2)
        assertEquals("@not a handle - テスト", body2)
    }

    @Test
    fun splitAuthorPrefix_returnsEmptyPrefixWhenNoSeparator() {
        val (prefix, body) = PostTranslator.splitAuthorPrefix("こんにちは世界")
        assertEquals("", prefix)
        assertEquals("こんにちは世界", body)
    }

    @Test
    fun parseGtxResponse_joinsMultiSegmentTranslation() {
        val raw = """[[["Hello world. ","こんにちは世界。",null,null,1],["How are you?","元気ですか？",null,null,1]],null,"ja"]"""
        val parsed = PostTranslator.parseGtxResponse(raw, "こんにちは世界。元気ですか？", "en")
        assertNotNull(parsed)
        assertEquals("Hello world. How are you?", parsed!!.translatedText)
        assertEquals("ja", parsed.sourceLanguage)
        assertEquals("en", parsed.targetLanguage)
        assertFalse(parsed.alreadyInTargetLanguage)
    }

    @Test
    fun parseGtxResponse_marksSameLanguageAsAlreadyInTarget() {
        val raw = """[[["Just a normal post","Just a normal post",null,null,1]],null,"en"]"""
        val parsed = PostTranslator.parseGtxResponse(raw, "Just a normal post", "en")
        assertNotNull(parsed)
        assertTrue(parsed!!.alreadyInTargetLanguage)
    }

    @Test
    fun parseGtxResponse_returnsNullOnMalformedJson() {
        assertNull(PostTranslator.parseGtxResponse("not json", "hello", "en"))
    }

    @Test
    fun deviceTargetLanguage_normalizesLegacyAndChineseCodes() {
        assertEquals("en", PostTranslator.deviceTargetLanguage(Locale.US))
        assertEquals("zh-CN", PostTranslator.deviceTargetLanguage(Locale.SIMPLIFIED_CHINESE))
        assertEquals("zh-TW", PostTranslator.deviceTargetLanguage(Locale.TRADITIONAL_CHINESE))
        assertEquals("he", PostTranslator.deviceTargetLanguage(Locale.Builder().setLanguage("iw").setRegion("IL").build()))
        assertEquals("id", PostTranslator.deviceTargetLanguage(Locale.Builder().setLanguage("in").setRegion("ID").build()))
    }

    @Test
    fun truncateForQuery_breaksAtWordOrSentenceBoundary() {
        val (shortText, shortTrunc) = PostTranslator.truncateForQuery("hello world", maxChars = 20)
        assertEquals("hello world", shortText)
        assertFalse(shortTrunc)

        val (capped, wasTrunc) = PostTranslator.truncateForQuery("first sentence here secondword", maxChars = 22)
        assertEquals("first sentence here", capped)
        assertTrue(wasTrunc)
    }

    @Test
    fun proxyConfigFor_handlesDirectHttpAuthSocksAndRejectsUnsupported() {
        assertEquals(java.net.Proxy.NO_PROXY, PostTranslator.proxyConfigFor("")?.proxy)

        val http = PostTranslator.proxyConfigFor("http://user:pass%21@127.0.0.1:8080")
        assertNotNull(http)
        assertEquals(java.net.Proxy.Type.HTTP, http!!.proxy.type())
        assertEquals("user", http.username)
        assertEquals("pass!", http.password)

        val socks = PostTranslator.proxyConfigFor("socks5h://127.0.0.1:1080")
        assertNotNull(socks)
        assertEquals(java.net.Proxy.Type.SOCKS, socks!!.proxy.type())

        assertNull(PostTranslator.proxyConfigFor("https://127.0.0.1:8443"))
        assertNull(PostTranslator.proxyConfigFor("socks5://user:pass@127.0.0.1:1080"))
        assertNull(PostTranslator.proxyConfigFor("http://127.0.0.1"))
    }

    @Test
    fun isUrlOnly_detectsRawLinksWithoutCaption() {
        assertTrue(PostTranslator.isUrlOnly("https://x.com/user/status/12345"))
        assertTrue(PostTranslator.isUrlOnly("  HTTP://example.com/a  "))
        assertFalse(PostTranslator.isUrlOnly("Check this out https://x.com/user/status/12345"))
        assertFalse(PostTranslator.isUrlOnly("こんにちは世界"))
    }

    @Test
    fun captionFromFilename_filtersIdsAndPreservesRealCaptions() {
        assertEquals("@user - こんにちは世界", PostTranslator.captionFromFilename("@user - こんにちは世界.mp4"))
        assertEquals("v1.2 新しいアップデート", PostTranslator.captionFromFilename("v1.2 新しいアップデート"))
        assertEquals("hola mundo bonito", PostTranslator.captionFromFilename("hola_mundo_bonito.jpg"))
        assertEquals("Bonjour le monde", PostTranslator.captionFromFilename("Bonjour le monde.mp4"))

        assertNull(PostTranslator.captionFromFilename("IMG_20270101_123456.jpg"))
        assertNull(PostTranslator.captionFromFilename("VID_20270101_123456.mp4"))
        assertNull(PostTranslator.captionFromFilename("Screenshot_20270101_221013_Comfort.png"))
        assertNull(PostTranslator.captionFromFilename("1892347123456789_1.jpg"))
        assertNull(PostTranslator.captionFromFilename("a1b2c3d4e5f67890.webp"))
        assertNull(PostTranslator.captionFromFilename("elonmusk_1892347123456_1.jpg"))
    }

    @Test
    fun primaryLanguageCode_distinguishesSimplifiedAndTraditionalChinese() {
        assertEquals("zh-cn", PostTranslator.primaryLanguageCode("zh-CN"))
        assertEquals("zh-cn", PostTranslator.primaryLanguageCode("zh-Hans"))
        assertEquals("zh-tw", PostTranslator.primaryLanguageCode("zh-TW"))
        assertEquals("zh-tw", PostTranslator.primaryLanguageCode("zh-HK"))
        assertEquals("zh-tw", PostTranslator.primaryLanguageCode("zh-Hant"))
        val raw = """[[["简体翻译","繁體原文",null,null,1]],null,"zh-TW"]"""
        val parsed = PostTranslator.parseGtxResponse(raw, "繁體原文", "zh-CN")
        assertNotNull(parsed)
        assertFalse(parsed!!.alreadyInTargetLanguage)
    }
}
