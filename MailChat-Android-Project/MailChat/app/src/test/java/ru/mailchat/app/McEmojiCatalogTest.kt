package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McEmojiCatalogTest {
    @Test
    fun searchFindsRussianNamesAndKeywordsAcrossCategories() {
        assertTrue(McEmojiCatalog.filter(null, "теннис").any { it.symbol == "🎾" })
        assertTrue(McEmojiCatalog.filter(null, "сердце").any { it.symbol == "❤️" })
    }

    @Test
    fun categoryFilterRestrictsResults() {
        val results = McEmojiCatalog.filter(McEmojiCategory.PEOPLE, "")
        assertTrue(results.isNotEmpty())
        assertTrue(results.all { it.category == McEmojiCategory.PEOPLE })
    }

    @Test
    fun skinToneIsAppliedOnlyToSupportedEmoji() {
        val hand = McEmojiCatalog.all.first { it.symbol == "👋" }
        val smile = McEmojiCatalog.all.first { it.symbol == "😀" }
        assertEquals("👋🏽", McEmojiCatalog.withSkinTone(hand, "🏽"))
        assertEquals("😀", McEmojiCatalog.withSkinTone(smile, "🏽"))
    }

    @Test
    fun recentEmojiMovesToFrontWithoutDuplicatesAndHonorsLimit() {
        assertEquals(listOf("🎾", "😀", "❤️"), McEmojiCatalog.updateRecent(listOf("😀", "🎾", "❤️"), "🎾"))
        assertEquals(listOf("a", "b"), McEmojiCatalog.updateRecent(listOf("b", "a"), "a", 2))
    }
}
