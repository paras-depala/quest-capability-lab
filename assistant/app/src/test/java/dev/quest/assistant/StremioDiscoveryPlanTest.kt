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
            StremioPage.entries.map { it.uri }
        )
        assertFalse(StremioPage.entries.any { it.uri.orEmpty().contains("autoPlay") })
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
