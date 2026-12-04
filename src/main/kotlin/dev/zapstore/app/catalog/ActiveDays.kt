package dev.zapstore.app.catalog

import android.content.Context
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/** The UTC day, ISO week (Monday start) and month in which a phone last reported to a catalog. */
data class Periods(val day: Long, val week: Long, val month: Long) {
    companion object {
        fun at(millis: Long): Periods {
            val day = Math.floorDiv(millis, DAY_MS)
            val date = LocalDate.ofEpochDay(day)
            // Epoch day 0 is a Thursday, so shifting by 3 starts weeks on Monday.
            return Periods(day, Math.floorDiv(day + 3, 7L), date.year * 12L + date.monthValue - 1)
        }

        private const val DAY_MS = 86_400_000L
    }
}

/**
 * Where a phone last reported to each catalog. See [ActiveDays].
 * Kept apart from the catalog database so clearing local storage does not make a phone count twice in a day.
 */
interface ActiveMark {
    operator fun get(catalogId: Long): Periods?
    operator fun set(catalogId: Long, periods: Periods)

    /** The UTC day of the last open that offered [catalogId] a report, answered or not. */
    fun attempted(catalogId: Long): Long?
    fun attempt(catalogId: Long, day: Long)

    /** Forgets a catalog that left the list. */
    fun remove(catalogId: Long)

    /** Kept for the life of the process. Tests, and builds that have no place to write. */
    class InMemory : ActiveMark {
        private val seen = ConcurrentHashMap<Long, Periods>()
        private val tried = ConcurrentHashMap<Long, Long>()
        override fun get(catalogId: Long) = seen[catalogId]
        override fun set(catalogId: Long, periods: Periods) {
            seen[catalogId] = periods
        }

        override fun attempted(catalogId: Long) = tried[catalogId]
        override fun attempt(catalogId: Long, day: Long) {
            tried[catalogId] = day
        }

        override fun remove(catalogId: Long) {
            seen.remove(catalogId)
            tried.remove(catalogId)
        }
    }
}

/**
 * What the `t` query says when Zapstore comes to the foreground: `d` for the first open in a UTC day,
 * with `w` after it for the first in an ISO week and `m` for the first in a month (`d`, `dw`, `dm` or
 * `dwm`). The relay counts them per day for daily, weekly and monthly users. Every other request sends none.
 *
 * Only Zapstore's own catalog is told, once per period. A relay that answered with HTTP 200 or 304 counts
 * as told (even if importing the downloaded bundle fails). A transport error or proxy/server error (429/5xx)
 * leaves the period unsent so the next relay or next open can still report it, while only the first open of
 * a day may skip the sync cooldown for it.
 *
 * The phone keeps the day, week and month numbers of the last report. What it sends is only the label
 * derived from them, never a date.
 */
class ActiveDays(private val mark: ActiveMark = ActiveMark.InMemory()) {
    /** The `t` for an open at [nowMillis], or empty when [catalogId] already knows about this period. */
    fun label(catalogId: Long, nowMillis: Long): String {
        val now = Periods.at(nowMillis)
        val last = mark[catalogId] ?: return "dwm"
        // A clock set back is no new day.
        if (now.day <= last.day) return ""
        return "d" + (if (last.week != now.week) "w" else "") + (if (last.month != now.month) "m" else "")
    }

    /** Records that [catalogId] answered a request that carried the period of [nowMillis]. */
    fun sent(catalogId: Long, nowMillis: Long) {
        mark[catalogId] = Periods.at(nowMillis)
    }

    /** Records that a request for [catalogId] was started with a `t`, so no other open today skips the cooldown for it. */
    fun attempt(catalogId: Long, nowMillis: Long) {
        mark.attempt(catalogId, Periods.at(nowMillis).day)
    }

    /** Whether [catalogId] was neither told nor tried today, so an open should sync even inside the cooldown. */
    fun due(catalogId: Long, nowMillis: Long): Boolean {
        val today = Periods.at(nowMillis).day
        val reported = mark[catalogId]?.day
        val attempted = mark.attempted(catalogId)
        return (reported == null || today > reported) && (attempted == null || today > attempted)
    }

    fun forget(catalogId: Long) = mark.remove(catalogId)
}

class PrefsActiveMark(context: Context) : ActiveMark {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun get(catalogId: Long): Periods? = parse(prefs.getString(key(catalogId), null))

    override fun set(catalogId: Long, periods: Periods) {
        prefs.edit().putString(key(catalogId), "${periods.day}:${periods.week}:${periods.month}").apply()
    }

    override fun attempted(catalogId: Long): Long? = prefs.getLong(attemptKey(catalogId), NONE).takeIf { it != NONE }

    override fun attempt(catalogId: Long, day: Long) {
        prefs.edit().putLong(attemptKey(catalogId), day).apply()
    }

    override fun remove(catalogId: Long) {
        prefs.edit().remove(key(catalogId)).remove(attemptKey(catalogId)).apply()
    }

    private fun key(catalogId: Long) = "catalog_$catalogId"

    private fun attemptKey(catalogId: Long) = "attempt_$catalogId"

    private fun parse(raw: String?): Periods? {
        val parts = raw?.split(':')?.mapNotNull(String::toLongOrNull) ?: return null
        return if (parts.size == 3) Periods(parts[0], parts[1], parts[2]) else null
    }

    private companion object {
        const val PREFS = "catalog_active_days"
        const val NONE = Long.MIN_VALUE
    }
}
