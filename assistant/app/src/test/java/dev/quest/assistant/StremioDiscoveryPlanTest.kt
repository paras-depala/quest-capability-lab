package dev.quest.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class StremioDiscoveryPlanTest {
    @Test fun destinationsAreFixedAndDoNotRequestPlaybackOrAddons() {
        assertEquals(
            listOf(
                null, "stremio:///board", "stremio:///discover", "stremio:///library",
                "stremio:///search?search=Friends", "stremio:///detail/series/tt0108778"
            ),
            StremioPage.entries.map { it.uri(StremioDiscoveryMetadata.SAMPLE_TITLE) }
        )
        assertFalse(StremioPage.entries.any { it.uri(StremioDiscoveryMetadata.SAMPLE_TITLE).orEmpty().contains("autoPlay") })
    }

    @Test fun searchEncodesTitlesAndRejectsMissingOrInvalidQueries() {
        assertEquals("stremio:///search?search=The%20Bear%20%26%20Me%2B%23%3F%25",
            StremioPage.SEARCH.uri("The Bear & Me+#?%"))
        assertEquals("stremio:///search?search=Am%C3%A9lie", StremioPage.SEARCH.uri("Amélie"))
        assertNull(StremioPage.SEARCH.uri())
        assertNull(StremioPage.SEARCH.uri(" "))
        assertNull(StremioPage.SEARCH.uri("Friends\nBoard"))
        assertNull(StremioPage.SEARCH.uri("a".repeat(161)))
        assertEquals("stremio:///library", StremioPage.LIBRARY.uri("ignored"))
    }

    @Test fun exportRetainsOnlyKnownLabelsAndScopedResourceIds() {
        assertEquals("search", StremioDiscoveryMetadata.label("Search"))
        assertNull(StremioDiscoveryMetadata.label("Search for a personal title"))
        assertNull(StremioDiscoveryMetadata.label("Private title"))
        assertEquals("open_search", StremioDiscoveryMetadata.resource("com.stremio.twod", "com.stremio.twod:id/open_search"))
        assertNull(StremioDiscoveryMetadata.resource("com.stremio.twod", "com.other:id/open_search"))
        assertNull(StremioDiscoveryMetadata.resource("com.stremio.twod", "com.stremio.twod:id/unauthorised@example.test"))
        assertEquals("EditText", StremioDiscoveryMetadata.role("android.widget.EditText"))
        assertEquals("Custom", StremioDiscoveryMetadata.role("com.stremio.SomeClass"))
    }
}
