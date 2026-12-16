package app.pact.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusStoreTest {
    @Test
    fun urlBarTextBecomesAHost() {
        assertEquals("youtube.com", FocusStore.hostOf("youtube.com"))
        assertEquals("m.youtube.com", FocusStore.hostOf("https://m.youtube.com/watch?v=1"))
        assertEquals("youtube.com", FocusStore.hostOf("www.YouTube.com/shorts"))
        assertEquals("x.com", FocusStore.hostOf("x.com:443/home"))
    }

    @Test
    fun searchTextIsNotAHost() {
        assertNull(FocusStore.hostOf("funny cat videos"))
        assertNull(FocusStore.hostOf(""))
        assertNull(FocusStore.hostOf(null))
    }

    @Test
    fun aSiteCoversItsSubdomainsOnly() {
        val sites = setOf("youtube.com", "x.com", "m.facebook.com")
        assertEquals("youtube.com", FocusStore.coveringSite(sites, "youtube.com"))
        assertEquals("youtube.com", FocusStore.coveringSite(sites, "music.m.youtube.com"))
        assertEquals("m.facebook.com", FocusStore.coveringSite(sites, "m.facebook.com"))
        assertNull(FocusStore.coveringSite(sites, "facebook.com"))
        assertNull(FocusStore.coveringSite(sites, "notyoutube.com"))
        assertNull(FocusStore.coveringSite(sites, "netflix.com"))
        assertNull(FocusStore.coveringSite(sites, "com"))
        assertNull(FocusStore.coveringSite(emptySet(), "x.com"))
    }

    @Test
    fun aGroupsWebsiteListIsCleaned() {
        assertEquals(
            setOf("youtube.com", "netflix.com", "hotstar.com"),
            sitesOf("YouTube.com, https://www.netflix.com/browse\nhotstar.com,,youtube.com"),
        )
        assertEquals(setOf("x.com", "reddit.com"), sitesOf("x.com reddit.com"))
        assertEquals(emptySet<String>(), sitesOf("localhost, not a site!, "))
        assertEquals(emptySet<String>(), sitesOf(""))
    }
}
