package dev.zapstore.iolite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialTest {
    private val catalog = "a".repeat(64)
    private val anchor = AppCoordinate(catalog, "dev.zap")

    @Test
    fun topLevelCommentOnUnclaimedAppDoesNotTagCatalog() {
        val tags = Social.commentTags(anchor)
        val root = "32267:$catalog:dev.zap"
        assertEquals(
            listOf(
                listOf("A", root), listOf("K", "32267"),
                listOf("a", root), listOf("k", "32267"),
                listOf("i", "dev.zap"),
            ),
            tags,
        )
        assertEquals(tags, Social.commentTags(anchor, author = catalog))
    }

    @Test
    fun topLevelCommentOnClaimedAppTagsItsAuthor() {
        val owner = "c".repeat(64)
        val tags = Social.commentTags(anchor, author = owner)
        val root = "32267:$catalog:dev.zap"
        assertEquals(
            listOf(
                listOf("A", root), listOf("K", "32267"), listOf("P", owner),
                listOf("a", root), listOf("k", "32267"), listOf("p", owner),
                listOf("i", "dev.zap"),
            ),
            tags,
        )
    }

    @Test
    fun replyNamesItsParentComment() {
        val owner = "c".repeat(64)
        val parent = CommentRecord("e".repeat(64), "b".repeat(64), 1, "hi", "dev.zap", null, null)
        val tags = Social.commentTags(anchor, parent, author = owner)
        assertTrue(listOf("P", owner) in tags)
        assertTrue(listOf("e", "e".repeat(64)) in tags)
        assertTrue(listOf("k", "1111") in tags)
        assertTrue(listOf("p", "b".repeat(64)) in tags)
        assertTrue(listOf("A", "32267:$catalog:dev.zap") in tags)
        assertTrue(Social.commentTags(anchor, parent).none { it.first() == "P" })
    }

    @Test
    fun commentNamesTheVersionItWasWrittenOn() {
        assertTrue(listOf("v", "1.2.3") in Social.commentTags(anchor, version = "1.2.3"))
        assertTrue(Social.commentTags(anchor, version = " ").none { it.first() == "v" })
    }

    @Test
    fun stackCommentAddressesTheStackByCoordinate() {
        val tags = Social.stackCommentTags(catalog, "daily")
        val root = "30267:$catalog:daily"
        assertEquals(
            listOf(
                listOf("A", root), listOf("K", "30267"), listOf("P", catalog),
                listOf("a", root), listOf("k", "30267"), listOf("p", catalog),
            ),
            tags,
        )
        val parent = CommentRecord("e".repeat(64), "b".repeat(64), 1, "hi", null, root, null)
        val reply = Social.stackCommentTags(catalog, "daily", parent)
        assertTrue(listOf("e", "e".repeat(64)) in reply)
        assertTrue(listOf("k", "1111") in reply)
        assertTrue(listOf("A", root) in reply)
    }

    @Test
    fun reportCarriesItsTypeOnTheAddress() {
        assertEquals(
            listOf(listOf("a", "32267:$catalog:dev.zap", "malware"), listOf("i", "dev.zap")),
            Social.reportTags(anchor, "malware"),
        )
    }

    @Test
    fun zapRequestPaysTheOwnerOnTheCatalogCoordinate() {
        val owner = "c".repeat(64)
        val tags = Social.zapRequestTags(anchor, owner, 21_000, listOf("wss://relay.test".normalizeRelayUrl()))
        assertEquals(
            listOf(
                listOf("relays", "wss://relay.test"),
                listOf("amount", "21000"),
                listOf("p", owner),
                listOf("a", "32267:$catalog:dev.zap"),
            ),
            tags,
        )
    }
}
