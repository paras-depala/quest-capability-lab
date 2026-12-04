package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class InstalledAppSearchTest {
    private val launcher="android.intent.category.LAUNCHER"
    private val home="com.oculus.intent.category.VR_HOME_LAUNCHER"
    private val youtube=AppTarget("YouTube VR","com.example.youtube","Main",launcher)
    private val homeEntry=youtube.copy(activityName="Home",category=home)
    private val music=AppTarget("YouTube Music","com.example.music","Main",launcher)
    private val other=AppTarget("Video","com.example.video","Main",launcher)

    @Test fun nativeLauncherSelectionAndDeduplication(){
        val r=InstalledAppSearch.select(listOf(youtube,homeEntry,other),"YouTube")
        assertEquals(listOf(homeEntry),r.entries)
        assertEquals(homeEntry,r.unique)
        assertFalse(r.truncated)
    }
    @Test fun ambiguityDoesNotAuthorizeAnApp(){
        val s=AppActionScope()
        val r=InstalledAppSearch.select(listOf(youtube,music,other),"YouTube")
        assertEquals(2,r.entries.size)
        assertNull(r.unique)
        s.remember(r)
        assertNull(s.get(youtube.packageName))
        val exact=InstalledAppSearch.select(listOf(youtube,music),"YouTube VR")
        s.remember(exact)
        assertEquals(youtube,s.get(youtube.packageName))
        assertNull(s.get(music.packageName))
        assertNull(AppActionScope().get(youtube.packageName))
    }
    @Test fun exactPackageAndMissingApp(){
        assertEquals(music,InstalledAppSearch.select(listOf(youtube,music),music.packageName).unique)
        assertTrue(InstalledAppSearch.select(listOf(youtube,music),"StreamYard").entries.isEmpty())
        assertFalse(InstalledAppSearch.validPackage("https://www.youtube.com"))
        assertFalse(InstalledAppSearch.validPackage("com.example/Activity"))
        assertTrue(InstalledAppSearch.validQuery("YouTube VR"))
        assertFalse(InstalledAppSearch.validQuery("!"))
        assertFalse(InstalledAppSearch.validQuery("a\nb"))
    }
    @Test fun resultsAreBoundedAndNoArbitraryComponent(){
        val rows=(1..30).map{AppTarget("Video "+it,"com.example.video"+it,"Main",launcher)}
        val r=InstalledAppSearch.select(rows,"Video")
        assertEquals(12,r.entries.size)
        assertTrue(r.truncated)
        assertNull(r.unique)
        assertTrue(InstalledAppSearch.select(listOf(other.copy(category="untrusted")),"Video").entries.isEmpty())
    }
    @Test fun questYouTubePackageResolvesTheHorizonLauncher(){
        val packageName="com.google.android.apps.youtube.vr.oculus"
        val questEntry=AppTarget("YouTube VR",packageName,"Main",home)
        assertEquals(packageName,MediaApp.YOUTUBE.packages.first())
        assertEquals(questEntry,InstalledAppSearch.select(listOf(questEntry,music),packageName).unique)
    }
    @Test fun diagnosticNamesMatchOnlyThePublishedMediaAppLabels(){
        assertTrue(MediaApp.STREMIO.recognizableLabel("Stremio 2D"))
        assertTrue(MediaApp.STREMIO.recognizableLabel("Stremio VR"))
        assertFalse(MediaApp.STREMIO.recognizableLabel("Stremio companion"))
        assertFalse(MediaApp.YOUTUBE.recognizableLabel("YouTube Music"))
        assertTrue(MediaApp.NETFLIX.missingLauncherDetail.contains("Meta Quest Browser"))
    }
    @Test fun stremioQuestStoreVariantsAreScopedToTheirExactPackages(){
        assertEquals("com.stremio.twod",MediaApp.STREMIO.packages.first())
        assertTrue("com.stremio.vrone" in MediaApp.STREMIO.packages)
        assertFalse("com.stremio.unrelated" in MediaApp.STREMIO.packages)
    }
}
