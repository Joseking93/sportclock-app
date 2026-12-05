package app.sportclock

import android.content.Context
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Kick-offs that moved after the daily data file was built: a delayed start (Man Utd v Coventry, 5 Dec 2026, went from
 * 15:00 to 16:35 UTC), or a match pushed back on the day. ESPN's scoreboard has the real time, so every time the phone
 * reads it (the score refresh, the live alert check) the time is compared with ours, and a difference of five minutes or
 * more replaces our start everywhere: the list, the NEXT UP card, the countdowns, the widget and the alerts. The row
 * shows "Moved". Kept on the phone for two days, keyed by our event id (which carries the listed time).
 */
object KickOffs {
    private val moved = ConcurrentHashMap<String, Instant>()
    @Volatile private var loaded = false
    @Volatile private var dirty = false
    private const val MIN_SHIFT_SECS = 5 * 60L
    private const val KEEP_SECS = 2 * 86400L

    /** The time the data file listed, from the id ("ENG|A v B|Kick-off|2026-12-05T15:00:00Z"). */
    fun listed(e: Event): Instant = runCatching { Instant.parse(e.id.substringAfterLast('|')) }.getOrDefault(e.start)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        Repo.prefs(ctx).getStringSet("kickoffs", emptySet()).orEmpty().forEach { r ->
            val p = r.split('\t')
            if (p.size == 2) p[1].toLongOrNull()?.let { moved[p[0]] = Instant.ofEpochSecond(it) }
        }
    }

    fun save(ctx: Context) {
        val cut = Instant.now().minusSeconds(KEEP_SECS)
        moved.entries.removeIf { it.value.isBefore(cut) }
        Repo.prefs(ctx).edit().putStringSet("kickoffs", moved.map { "${it.key}\t${it.value.epochSecond}" }.toSet()).apply()
    }

    /** ESPN's kick-off for [e]: remembered when it is five minutes or more off the listed time, forgotten when it agrees again. */
    fun note(e: Event, espn: Instant) {
        if (Math.abs(espn.epochSecond - listed(e).epochSecond) >= MIN_SHIFT_SECS) { if (moved.put(e.id, espn) != espn) dirty = true }
        else if (moved.remove(e.id) != null) dirty = true
    }

    /** True once after a kick-off was found moved (or back), so the caller saves, re-sorts and re-arms the alerts. */
    fun takeDirty(): Boolean = dirty.also { dirty = false }

    /** [events] with the moved kick-offs in place, re-sorted; the same list when nothing moved. */
    fun apply(events: List<Event>): List<Event> {
        if (moved.isEmpty() && events.none { it.movedFrom?.startsWith("espn:") == true }) return events
        var changed = false
        val out = events.map { e ->
            val target = moved[e.id] ?: listed(e).takeIf { e.start != it && e.movedFrom == "espn:" + it }   // moved back
            if (target == null || target == e.start) e
            else { changed = true; e.copy(start = target, movedFrom = if (target == listed(e)) null else "espn:" + listed(e)) }
        }
        return if (changed) out.sortedBy { it.start } else events
    }

    /** For tests. */
    internal fun clear() { moved.clear(); dirty = false; loaded = false }
}
