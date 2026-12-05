package app.sportclock

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

const val SITE = "https://sportclock.pages.dev"

enum class Filter(val label: String) { FOLLOWING("Following"), ALL("All"), FOOTBALL("Football"), MOTORSPORT("Motorsport"), FIGHT("Fight"), NFL("NFL") }
fun Filter.sport(): Sport? = when (this) { Filter.FOOTBALL -> Sport.FOOTBALL; Filter.MOTORSPORT -> Sport.MOTORSPORT; Filter.FIGHT -> Sport.COMBAT
    Filter.NFL -> Sport.NFL; else -> null }

data class Data(val events: List<Event>, val generated: String, val attribution: String, val fetchedAt: Instant?)
/** A match state as the score source sent it; [detail] is its own wording ("45'", "HT", "FT"). */
data class Score(val status: String, val home: Int?, val away: Int?, val minute: Int?, val detail: String = "", val espnId: String? = null, val league: String? = null)
data class Scores(val matches: Map<String, Score>, val fetchedAt: Instant?, val error: String?)

/** One card in the swipeable NEXT UP pager: the next event for one thing you follow. */
data class Hero(val token: String?, val event: Event, val person: Person?)

object Repo {
    private val _data = MutableStateFlow<Data?>(null)
    val data: StateFlow<Data?> = _data

    private fun cache(ctx: Context) = File(ctx.filesDir, "data.json")
    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("sportclock", Context.MODE_PRIVATE)

    /** Cached copy first (instant, offline), then the network when the copy is older than [maxAgeMin]. */
    suspend fun load(ctx: Context, maxAgeMin: Long = 30): Data? = withContext(Dispatchers.IO) {
        val f = cache(ctx)
        if (_data.value == null && f.exists()) runCatching { _data.value = toData(f.readText(), Instant.ofEpochMilli(f.lastModified())) }
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < maxAgeMin * 60_000
        if (!fresh) runCatching {
            val body = get("$SITE/data.json")
            val d = toData(body, Instant.now())
            f.writeText(body)
            _data.value = d
        }
        if (Nfl.enabled(ctx)) _data.value?.let { d ->
            val nfl = runCatching { Nfl.events(ctx) }.getOrDefault(emptyList())
            if (nfl.isNotEmpty()) _data.value = d.copy(events = (d.events.filter { it.code != "NFL" } + nfl).sortedBy { it.start })
        }
        // cup ties of the clubs you follow (Carabao Cup, FA Cup, Copa del Rey, DFB-Pokal, Europa League…), and the games of
        // the countries you follow (qualifiers, tournaments, friendlies)
        _data.value?.let { d ->
            val base = d.events.filter { !it.id.startsWith("CUP|") && !isWalkout(it) }
            val cups = runCatching { Cups.events(ctx, base) }.getOrDefault(emptyList())
            val nations = runCatching { Nations.events(ctx) }.getOrDefault(emptyList())
            // and the estimated main-event walkout of each fight night (Fights.kt)
            val walks = walkouts(base, UfcCardSize.get())
            val extra = (cups + nations + walks).distinctBy { it.id }
            if (extra.isNotEmpty() || base.size != d.events.size) _data.value = d.copy(events = (base + extra).sortedBy { it.start })
        }
        // kick-offs ESPN has moved since the file was built (KickOffs.kt)
        KickOffs.load(ctx)
        applyKickOffs()
        _data.value
    }

    private fun toData(json: String, at: Instant?): Data {
        val (events, root) = parseEvents(json)
        return Data(events, root.optString("generated"), root.optString("attribution", "Football data provided by the Football-Data.org API"), at)
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "SportClock-Android/2.0")
        c.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
    }

    /** Puts the moved kick-offs into the loaded events (a no-op when none moved). */
    fun applyKickOffs() { _data.value?.let { d -> val a = KickOffs.apply(d.events); if (a !== d.events) _data.value = d.copy(events = a) } }

    /** After a score refresh or live check found a kick-off moved: keep it, move it in the list, and re-arm the alerts. */
    fun kickOffsChanged(ctx: Context) {
        if (!KickOffs.takeDirty()) return
        KickOffs.save(ctx)
        applyKickOffs()
        _data.value?.let { runCatching { Alerts.reschedule(ctx, it.events) } }
    }

    /** Football scores for these events, fetched by the phone from ESPN (see Feeds.kt). Keyed by our event id. */
    suspend fun scores(events: List<Event>): Scores {
        if (events.isEmpty()) return Scores(emptyMap(), null, null)
        return runCatching {
            val nfl = events.filter { it.code == "NFL" }
            Scores(espnScores(events.filter { it.code != "NFL" }) + (if (nfl.isEmpty()) emptyMap() else runCatching { Nfl.scores(nfl) }.getOrDefault(emptyMap())),
                Instant.now(), null)
        }.getOrElse { Scores(emptyMap(), null, "network") }
    }

    /* ---------- what Jose chose ---------- */
    private val DEFAULT_FOLLOWS = setOf("c:F1", "t:Manchester United", "c:UFC")
    fun follows(ctx: Context): Set<String> = prefs(ctx).getStringSet("follows", null) ?: DEFAULT_FOLLOWS
    fun setFollows(ctx: Context, s: Set<String>) = prefs(ctx).edit().putStringSet("follows", s).apply()

    /** A new install: nothing chosen yet and no sign of use, so the welcome page asks what to follow. */
    fun isNewInstall(ctx: Context): Boolean {
        val p = prefs(ctx)
        return !p.getBoolean("welcomed", false) &&
            listOf("follows", "myTab", "alerts", "alertPicked", "pinned", "updateChecked", "liveState", "lead", "textScale").none { p.contains(it) }
    }
    fun setWelcomed(ctx: Context) = prefs(ctx).edit().putBoolean("welcomed", true).apply()
    fun setFollow(ctx: Context, token: String, on: Boolean) {
        val s = follows(ctx).toMutableSet(); if (on) s += token else s -= token
        prefs(ctx).edit().putStringSet("follows", s).apply()
    }
    /** The favourite for this kind; "none" means you chose to have none (football cards then show both badges). */
    fun fav(ctx: Context, kind: Kind): Person? = person(prefs(ctx).getString("fav_${kind.name}", null) ?: when (kind) {
        Kind.DRIVER -> "lewis-hamilton"; Kind.FIGHTER -> "alexander-volkanovski"; Kind.PLAYER -> "bruno-fernandes"; else -> "none" })
    fun setFav(ctx: Context, p: Person) = prefs(ctx).edit().putString("fav_${p.kind.name}", p.id).apply()
    fun clearFav(ctx: Context, kind: Kind) = prefs(ctx).edit().putString("fav_${kind.name}", "none").apply()
    fun pinned(ctx: Context): String? = prefs(ctx).getString("pinned", null)
    fun setPinned(ctx: Context, token: String?) = prefs(ctx).edit().putString("pinned", token).apply()

    /** Your NEXT UP choices that differ from [onNextUpByDefault]: "+c:ESP" puts La Liga's card back, "-t:Arsenal" takes Arsenal's away. */
    fun nextUpPicks(ctx: Context): Set<String> = prefs(ctx).getStringSet("nextUp", null) ?: emptySet()
    fun setNextUp(ctx: Context, token: String, on: Boolean) {
        val s = nextUpPicks(ctx).filter { it.substring(1) != token }.toMutableSet()
        if (on != onNextUpByDefault(token)) s += (if (on) "+" else "-") + token
        prefs(ctx).edit().putStringSet("nextUp", s).apply()
    }
}

/**
 * A followed football league fills your Following list but gets no NEXT UP card of its own: following La Liga for its
 * table and scores shouldn't put Athletic v Espanyol on top. Your clubs, countries, F1 and the other series do get cards.
 */
fun onNextUpByDefault(token: String) = !(token.startsWith("c:") && tokenSport(token) == Sport.FOOTBALL)
fun onNextUp(token: String, picks: Set<String>) = when {
    "+$token" in picks -> true
    "-$token" in picks -> false
    else -> onNextUpByDefault(token)
}

/** Whose photo leads a hero card: the favourite driver for F1, fighter for UFC, boxer on their own fight, player for a followed club. */
fun heroPerson(token: String?, e: Event, favs: Map<Kind, Person?>): Person? = when {
    e.sport == Sport.NFL -> favs[Kind.NFL_PLAYER]
    token?.startsWith("t:") == true -> favs[Kind.PLAYER]
    e.code == "BOX" -> favs[Kind.BOXER]?.takeIf { billedOn(it, e) }
    e.code == "F1" -> favs[Kind.DRIVER]
    e.code == "UFC" -> favs[Kind.FIGHTER]
    else -> null
}

/** Whether [p] is on this fight: "Fury v Joshua" has Fury, "Lauren Price v Kotaskova" has Price. */
fun billedOn(p: Person, e: Event): Boolean {
    val key = personKey(p.billed.ifBlank { p.name.substringAfterLast(' ') })
    return key.isNotBlank() && personKey(e.title).split(Regex("[^a-z0-9]+")).contains(key)
}

/** How long a club's finished match stays on its card, with the score and Highlights, before the card moves on. */
const val AFTERGLOW_SECS = 3 * 3600L

/**
 * The swipeable NEXT UP cards: one per followed thing that has something coming and is on NEXT UP ([picks], see
 * [onNextUp]), soonest first, the pinned one always first (pinning a card keeps it even if its kind is off).
 * With [follow] (Home), a card stays with what is on now instead of skipping it: a match or session in progress keeps
 * its card while it is live, and a club's match keeps it for [AFTERGLOW_SECS] after the end (full time, Highlights).
 * The widget leaves [follow] off: it redraws too rarely to show a live score.
 */
fun heroes(events: List<Event>, follows: Set<String>, pinned: String?, filter: Filter, favs: Map<Kind, Person?>, now: Instant,
           picks: Set<String> = emptySet(), follow: Boolean = false): List<Hero> {
    val sport = filter.sport()
    val tokens = follows.filter { (sport == null || tokenSport(it) == sport) && (it == pinned || onNextUp(it, picks)) }
    val cards = tokens.mapNotNull { t ->
        val mine = events.filter { tokenMatches(t, it) }
        val held = if (!follow) null else mine.firstOrNull { it.inProgress(now) }
            ?: mine.lastOrNull { t.startsWith("t:") && it.teams.size == 2 && it.over(now) && it.end.isAfter(now.minusSeconds(AFTERGLOW_SECS)) }
        (held ?: mine.firstOrNull { !it.started(now) && !it.over(now) })?.let { Hero(t, it, heroPerson(t, it, favs)) }
    }.sortedBy { heroWhen(it.event, now) }
    if (cards.isEmpty() && sport != null) {
        events.firstOrNull { it.sport == sport && !it.started(now) && !it.over(now) }?.let { return listOf(Hero(null, it, heroPerson(null, it, favs))) }
    }
    val pin = cards.firstOrNull { it.token == pinned }
    return if (pin != null) listOf(pin) + (cards - pin) else cards
}

/** Card order: what is on now and what just finished come before what is still to come, each by its own time. */
private fun heroWhen(e: Event, now: Instant): Instant = if (e.over(now)) e.end else e.start

/** What a NEXT UP card is showing: still to come, on now, or a finished match kept for its result. */
enum class HeroState { NEXT, LIVE, DONE }
fun heroState(e: Event, now: Instant, score: Score?): HeroState = when {
    score?.status == "FINISHED" || (e.over(now) && e.started(now)) -> if (e.started(now)) HeroState.DONE else HeroState.NEXT
    e.inProgress(now) -> HeroState.LIVE
    else -> HeroState.NEXT
}

/** The list under the heroes: what the pill selects, from now, without the card on screen. */
fun listEvents(events: List<Event>, follows: Set<String>, filter: Filter, now: Instant, exclude: String?): List<Event> {
    val sport = filter.sport()
    val anyFollowedInSport = sport != null && events.any { it.sport == sport && followed(it, follows) }
    val horizon = now.plusSeconds(if (filter == Filter.ALL) 2 * 86400L else 14 * 86400L)
    return events.filter { e ->
        !e.over(now) && e.start.isBefore(horizon) && e.id != exclude && when (filter) {
            Filter.FOLLOWING -> followed(e, follows)
            Filter.ALL -> true
            else -> e.sport == sport && (!anyFollowedInSport || followed(e, follows))
        }
    }
}
