package app.tally.scratch

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** What changed between two checks of the prize data. */
class Changes(
    val topGone: List<String>,
    val newGames: List<String>,
    val watchedClaimed: List<String>,
    val asOf: String,
) {
    val isEmpty get() = topGone.isEmpty() && newGames.isEmpty() && watchedClaimed.isEmpty()

    fun toJson(): String = JSONObject().apply {
        put("topGone", JSONArray(topGone)); put("newGames", JSONArray(newGames))
        put("watchedClaimed", JSONArray(watchedClaimed)); put("asOf", asOf)
    }.toString()

    companion object {
        fun fromJson(s: String): Changes {
            val o = JSONObject(s)
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            return Changes(list("topGone"), list("newGames"), list("watchedClaimed"), o.optString("asOf"))
        }
    }
}

class Repo(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("tally", Context.MODE_PRIVATE)
    private val cacheFile = File(ctx.filesDir, "games.json")

    companion object {
        const val CSV_URL = "https://www.texaslottery.com/export/sites/lottery/Games/Scratch_Offs/scratchoff.csv"
        const val DATA_URL = "https://raw.githubusercontent.com/maverickanderson2014-lang/Tally-Scratch/data/tx.json"
        const val SITE_URL = "https://www.texaslottery.com/export/sites/lottery/Games/Scratch_Offs/all.html"

        fun get(url: String): String {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Tally/1.0")
            try {
                if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
                return c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }
    }

    fun cached(): Snapshot? = try {
        if (cacheFile.exists()) Snapshot.fromJson(cacheFile.readText()) else null
    } catch (_: Exception) { null }

    /**
     * Gets fresh data. Prize counts come straight from the Texas Lottery's file; odds and
     * ticket counts come from Tally's daily copy on GitHub. Either one alone still works.
     */
    fun fetch(): Snapshot {
        val old = cached()
        val fromGitHub = try { Snapshot.fromJson(get(DATA_URL)) } catch (_: Exception) { null }
        val fromTexas = try { TexasCsv.parse(get(CSV_URL)) } catch (_: Exception) { null }
        val metaSource = (fromGitHub?.games.orEmpty() + old?.games.orEmpty()).groupBy { it.num }
        val result = when {
            fromTexas != null -> Snapshot(fromTexas.asOf, fromTexas.games.map { g ->
                g.withMeta(metaSource[g.num]?.firstOrNull { it.odds != null || it.tickets != null || it.start != null })
            })
            fromGitHub != null -> fromGitHub
            else -> error("Couldn't reach the Texas Lottery or Tally's data. Check your connection.")
        }
        cacheFile.writeText(result.toJson())
        prefs.edit().putLong("fetchedAt", System.currentTimeMillis()).apply()
        return result
    }

    val fetchedAt: Long get() = prefs.getLong("fetchedAt", 0)

    // ---- watched games ----
    fun watched(): Set<Int> = prefs.getStringSet("watched", emptySet())!!.mapNotNull { it.toIntOrNull() }.toSet()
    fun isWatched(num: Int) = num in watched()
    fun toggleWatch(num: Int): Boolean {
        val s = watched().toMutableSet()
        val on = if (num in s) { s.remove(num); false } else { s.add(num); true }
        prefs.edit().putStringSet("watched", s.map { it.toString() }.toSet()).apply()
        return on
    }

    // ---- alerts settings ----
    var alertsOn: Boolean
        get() = prefs.getBoolean("alertsOn", true)
        set(v) = prefs.edit().putBoolean("alertsOn", v).apply()
    var alertHour: Int
        get() = prefs.getInt("alertHour", 10)
        set(v) = prefs.edit().putInt("alertHour", v).apply()
    var dailySummary: Boolean
        get() = prefs.getBoolean("dailySummary", true)
        set(v) = prefs.edit().putBoolean("dailySummary", v).apply()
    var askedNotify: Boolean
        get() = prefs.getBoolean("askedNotify", false)
        set(v) = prefs.edit().putBoolean("askedNotify", v).apply()

    // ---- change tracking ----
    /**
     * Compares fresh data with the last data seen, remembers the fresh data, and returns
     * what changed. The first time it only remembers.
     */
    fun diffAndRemember(s: Snapshot): Changes? {
        val prev = prefs.getString("seen", null)?.let { txt ->
            try {
                val o = JSONObject(txt)
                o.keys().asSequence().associate { it.toInt() to o.getLong(it) }
            } catch (_: Exception) { null }
        }
        val now = JSONObject().apply { s.games.forEach { put(it.num.toString(), it.topLeft) } }
        prefs.edit().putString("seen", now.toString()).apply()
        if (prev == null || prev.isEmpty()) return null
        val watched = watched()
        val gone = s.games.filter { it.topGone && (prev[it.num] ?: 0L) > 0L }.map { it.name }
        val added = s.games.filter { it.num !in prev }.map { "${it.name} (${Fmt.money(it.price)})" }
        val claimed = s.games.filter { it.num in watched && !it.topGone && (prev[it.num] ?: 0L) > it.topLeft }
            .map { "${it.name}: ${it.topLeft} of ${it.topTotal} left" }
        val c = Changes(gone, added, claimed, s.asOf)
        if (!c.isEmpty) prefs.edit().putString("lastChanges", c.toJson()).putLong("lastChangesAt", System.currentTimeMillis()).apply()
        return c
    }

    /** The newest changes found, kept for two days so the home screen can show them. */
    fun recentChanges(): Changes? {
        val at = prefs.getLong("lastChangesAt", 0)
        if (System.currentTimeMillis() - at > 2 * 24 * 3600_000L) return null
        return prefs.getString("lastChanges", null)?.let { try { Changes.fromJson(it) } catch (_: Exception) { null } }
    }

    fun dismissChanges() = prefs.edit().remove("lastChanges").apply()
}
