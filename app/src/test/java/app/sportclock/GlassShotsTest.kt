package app.sportclock

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.util.TimeZone

/** The liquid-glass look (2.38) on a phone-sized screen, tab bar included. PNGs in build/theme-shots; run with SC_SHOTS=1. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class GlassShotsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    init { TimeZone.setDefault(TimeZone.getTimeZone("Africa/Nairobi")) }
    private val events = parseEvents(File("../../sportclock/data.json").readText()).first.let { es ->
        if (es.any { it.teams == listOf("Liverpool", "Manchester United") }) es else (es + Event("ENG|Liverpool v Manchester United|Kick-off|2026-11-22T16:30:00Z",
            Sport.FOOTBALL, "ENG", "Premier League", "Liverpool v Manchester United", "Kick-off", Instant.parse("2026-11-22T16:30:00Z"), 115, "Anfield",
            "confirmed", listOf("Liverpool", "Manchester United"), null, null, null)).sortedBy { it.start } }
    private val lvMu = events.first { it.teams == listOf("Liverpool", "Manchester United") }

    private fun settle(secs: Int) = repeat(secs * 2) { Thread.sleep(500); rule.mainClock.advanceTimeBy(500); rule.waitForIdle() }
    private fun save(name: String) {
        val dir = File("build/theme-shots").apply { mkdirs() }
        val bmp = rule.runOnIdle {
            val v = rule.activity.window.decorView
            Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
        }
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The app's frame as MainActivity draws it: the wash, the screen, the floating bar. */
    @Composable
    private fun Frame(sel: Tab, content: @Composable () -> Unit) {
        val b = remember { Backdrop() }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().backdropSource(b)) {
                GlassWash(Modifier.matchParentSize())
                CompositionLocalProvider(LocalBarSpace provides 92.dp) { Box(Modifier.statusBarsPadding()) { content() } }
            }
            GlassTabBar(b, Tab.entries.map { t ->
                BarItem(t.label, t == sel, {}) { tint -> Icon(t.icon, null, Modifier.size(23.dp), tint = tint) }
            }, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp).padding(horizontal = 14.dp))
        }
    }

    @Test fun glassHome() {
        assumeTrue(System.getenv("SC_SHOTS") == "1")
        val ctx = rule.activity
        Repo.setFollows(ctx, setOf("c:F1", "c:UFC", "c:ESP", "c:ENG", "t:Manchester United", "t:Kenya")); AlertChoices.load(ctx)
        val s = AppState(ctx)
        val now = lvMu.start.plusSeconds(58 * 60)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            SportClockTheme("night", "dark") { Frame(Tab.HOME) { HomeScreen(s, events, now, mapOf(lvMu.id to Score("IN_PLAY", 1, 2, null, "58'")), {}, {}) } }
        }
        settle(12)
        save("glass-home.png")
    }

    @Test fun glassHomeLight() {
        assumeTrue(System.getenv("SC_SHOTS") == "1")
        val ctx = rule.activity
        Repo.setFollows(ctx, setOf("c:F1", "c:UFC", "c:ESP", "c:ENG", "t:Manchester United", "t:Kenya")); AlertChoices.load(ctx)
        val s = AppState(ctx)
        val now = lvMu.start.minusSeconds(3 * 3600)
        rule.mainClock.autoAdvance = false
        rule.setContent { SportClockTheme("night", "light") { Frame(Tab.HOME) { HomeScreen(s, events, now, emptyMap(), {}, {}) } } }
        settle(12)
        save("glass-home-light.png")
    }

    @Test fun glassMatch() {
        assumeTrue(System.getenv("SC_SHOTS") == "1")
        val played = Event("ENG|ars", Sport.FOOTBALL, "ENG", "Premier League", "Arsenal v Hull City", "Kick-off", Instant.parse("2026-11-07T15:00:00Z"), 115, "",
            "confirmed", listOf("Arsenal", "Hull City"), null, null, null)
        val ft = Score("FINISHED", 1, 0, null, "FT", "401878760", "eng.1")
        Themes.compOn = false        // the plain look, so the clubs' own colours glow behind it
        rule.setContent {
            SportClockTheme("night", "dark") {
                Box(Modifier.fillMaxSize()) {
                    GlassWash(Modifier.matchParentSize(), SheetWash.colors)
                    Column(Modifier.statusBarsPadding().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 32.dp)) {
                        MatchPage(played, Instant.now(), ft, null, {}, {}, startTab = "Stats") {}
                    }
                }
            }
        }
        repeat(30) { Thread.sleep(500); rule.waitForIdle() }
        save("glass-match.png")
        Themes.compOn = true
    }

    @Test fun glassF1() {
        assumeTrue(System.getenv("SC_SHOTS") == "1")
        F1Now.snap = parseF1(org.json.JSONObject(javaClass.getResource("/f1-austin-quali.json")!!.readText())); F1Now.at = System.currentTimeMillis()
        val now = Instant.parse("2026-10-24T23:00:00Z")
        rule.mainClock.autoAdvance = false
        rule.setContent { SportClockTheme("night", "dark") { Frame(Tab.MINE) { F1Hub(events, now, {}, {}, action = "Close", start = 2) } } }
        settle(4)
        save("glass-f1.png")
    }
}
