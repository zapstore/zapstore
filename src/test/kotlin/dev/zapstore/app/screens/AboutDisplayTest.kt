package dev.zapstore.app.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutDisplayTest {
    @Test
    fun identicalAboutAndListingHidesGeneratedLabel() {
        val text = "A minimalist recipe keeper that extracts clean recipes from any website."
        val display = aboutDisplay(generated = text, listing = text, summary = "", showOriginal = false)
        assertEquals(text, display.text)
        assertFalse(display.showSourceNote)
        assertFalse(display.canSwap)
        assertFalse(display.showingOriginal)
        assertTrue(display.collapsible)
    }

    @Test
    fun whitespaceTrailingPeriodAndCaseOnlyDifferencesCountAsSame() {
        val listingWrapped = "Explore Nostr through relay feeds.\nDiscover conversations and share notes."
        val generatedFlat = "Explore Nostr through relay feeds. Discover conversations and share notes."
        val wrapped = aboutDisplay(generated = generatedFlat, listing = listingWrapped, summary = "", showOriginal = false)
        assertEquals(listingWrapped, wrapped.text)
        assertFalse(wrapped.showSourceNote)
        assertFalse(wrapped.canSwap)

        val noPeriod = aboutDisplay(
            generated = "Panic button app for triggering a ripple effect.",
            listing = "Panic button app for triggering a ripple effect",
            summary = "",
            showOriginal = false,
        )
        assertFalse(noPeriod.showSourceNote)

        val capitalized = aboutDisplay(
            generated = "An Android app that saves shared files.",
            listing = "an Android app that saves shared files.",
            summary = "",
            showOriginal = false,
        )
        assertFalse(capitalized.showSourceNote)
    }

    @Test
    fun distinctGeneratedSummaryShowsNoteAndAllowsSwap() {
        val generated = "Catalog summary of what the app does."
        val listing = "Long developer description with many details and features."

        val summaryView = aboutDisplay(generated = generated, listing = listing, summary = "", showOriginal = false)
        assertEquals(generated, summaryView.text)
        assertTrue(summaryView.showSourceNote)
        assertTrue(summaryView.canSwap)
        assertFalse(summaryView.showingOriginal)
        assertFalse(summaryView.collapsible)

        val originalView = aboutDisplay(generated = generated, listing = listing, summary = "", showOriginal = true)
        assertEquals(listing, originalView.text)
        assertTrue(originalView.showSourceNote)
        assertTrue(originalView.canSwap)
        assertTrue(originalView.showingOriginal)
        assertFalse(originalView.collapsible)
    }

    @Test
    fun generatedWithoutListingShowsNoteWithoutSwapUnlessEqualToSummary() {
        val distinct = aboutDisplay(generated = "Generated from source.", listing = "", summary = "Short tag", showOriginal = false)
        assertEquals("Generated from source.", distinct.text)
        assertTrue(distinct.showSourceNote)
        assertFalse(distinct.canSwap)

        val sameAsSummary = aboutDisplay(generated = "Short tag.", listing = "", summary = "Short tag", showOriginal = false)
        assertEquals("Short tag", sameAsSummary.text)
        assertFalse(sameAsSummary.showSourceNote)
        assertFalse(sameAsSummary.canSwap)
    }

    @Test
    fun missingGeneratedFallsBackToListingThenSummaryWithNoNote() {
        val fromListing = aboutDisplay(generated = "", listing = "Developer text", summary = "Short", showOriginal = false)
        assertEquals("Developer text", fromListing.text)
        assertFalse(fromListing.showSourceNote)
        assertTrue(fromListing.collapsible)

        val fromSummary = aboutDisplay(generated = "", listing = "", summary = "Short", showOriginal = false)
        assertEquals("Short", fromSummary.text)
        assertFalse(fromSummary.showSourceNote)

        val empty = aboutDisplay(generated = "", listing = "", summary = "", showOriginal = false)
        assertEquals("", empty.text)
        assertFalse(empty.showSourceNote)
    }
}
