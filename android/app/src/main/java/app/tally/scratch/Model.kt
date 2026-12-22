package app.tally.scratch

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max

class Prize(val label: String, val value: Double?, val total: Long, val claimed: Long) {
    val left: Long get() = max(0L, total - claimed)
}

/** One scratch-off game with its prize counts and the estimates worked out from them. */
class Game(
    val num: Int,
    val name: String,
    val price: Double,
    val closeDate: String,
    val start: String?,
    val odds: Double?,
    val tickets: Long?,
    val image: String,
    val details: String?,
    val prizes: List<Prize>,
    val totalPrizes: Long,
    val totalClaimed: Long,
) {
    val top: Prize? get() = prizes.firstOrNull()
    val topLeft: Long get() = top?.left ?: 0
    val topTotal: Long get() = top?.total ?: 0
    /** Every top prize has been claimed, but the game can still be on sale. */
    val topGone: Boolean get() = topTotal > 0 && topLeft == 0L
    val prizesLeft: Long get() = max(0L, totalPrizes - totalClaimed)
    val fracLeft: Double get() = if (totalPrizes > 0) prizesLeft.toDouble() / totalPrizes else 1.0

    /** Estimate: tickets still unsold, assuming prizes get claimed at the same pace tickets sell. */
    val ticketsLeft: Double? get() = tickets?.let { it * fracLeft }?.takeIf { it > 0 }

    /** Estimated chance that one ticket bought today holds a top prize: 1 in this many. */
    val topChance: Double? get() = ticketsLeft?.let { t -> if (topLeft > 0) t / topLeft else null }

    private val moneyLeft: Double get() = prizes.sumOf { (it.value ?: 0.0) * it.left }
    private val moneyPrinted: Double get() = prizes.sumOf { (it.value ?: 0.0) * it.total }

    /** Estimated prize money paid back per $1 spent on a ticket today. */
    val returnNow: Double? get() = ticketsLeft?.let { t -> if (price > 0) moneyLeft / t / price else null }

    /** The same figure for the whole game when it launched. */
    val returnStart: Double? get() = tickets?.let { t -> if (price > 0 && t > 0) moneyPrinted / t / price else null }

    val notStarted: Boolean
        get() = start?.let { s -> parseDate(s)?.let { it > System.currentTimeMillis() } } ?: false

    fun toJson(): JSONObject = JSONObject().apply {
        put("num", num); put("name", name); put("price", price); put("closeDate", closeDate)
        start?.let { put("start", it) }; odds?.let { put("odds", it) }; tickets?.let { put("tickets", it) }
        put("image", image); details?.let { put("details", it) }
        put("totalPrizes", totalPrizes); put("totalClaimed", totalClaimed)
        put("prizes", JSONArray().apply {
            prizes.forEach { p ->
                put(JSONObject().apply {
                    put("label", p.label); p.value?.let { put("value", it) }
                    put("total", p.total); put("claimed", p.claimed)
                })
            }
        })
    }

    fun withMeta(m: Game?): Game = if (m == null) this else Game(
        num, name, price, closeDate, m.start ?: start, m.odds ?: odds, m.tickets ?: tickets,
        image, m.details ?: details, prizes, totalPrizes, totalClaimed
    )

    companion object {
        fun imageFor(num: Int) =
            "https://www.texaslottery.com/export/sites/lottery/Images/scratchoffs/${num}_img1.gif"

        fun fromJson(o: JSONObject): Game {
            val ps = o.optJSONArray("prizes") ?: JSONArray()
            val prizes = (0 until ps.length()).map { i ->
                val p = ps.getJSONObject(i)
                Prize(
                    p.optString("label"),
                    if (p.has("value") && !p.isNull("value")) p.getDouble("value") else null,
                    p.optLong("total"), p.optLong("claimed")
                )
            }.sortedByDescending { it.value ?: 0.0 }
            val num = o.getInt("num")
            return Game(
                num, o.optString("name"), o.optDouble("price", 0.0), o.optString("closeDate"),
                o.optString("start").ifBlank { null },
                if (o.has("odds")) o.getDouble("odds") else null,
                if (o.has("tickets")) o.getLong("tickets") else null,
                o.optString("image").ifBlank { imageFor(num) },
                o.optString("details").ifBlank { null },
                prizes, o.optLong("totalPrizes"), o.optLong("totalClaimed")
            )
        }

        fun parseDate(s: String): Long? {
            for (f in listOf("MM/dd/yy", "MM/dd/yyyy")) {
                try {
                    val d = SimpleDateFormat(f, Locale.US).apply { isLenient = false }.parse(s)
                    if (d != null) return d.time
                } catch (_: Exception) {}
            }
            return null
        }
    }
}

class Snapshot(val asOf: String, val games: List<Game>) {
    fun toJson(): String = JSONObject().apply {
        put("asOf", asOf)
        put("games", JSONArray().apply { games.forEach { put(it.toJson()) } })
    }.toString()

    companion object {
        fun fromJson(text: String): Snapshot {
            val o = JSONObject(text)
            val arr = o.getJSONArray("games")
            return Snapshot(o.optString("asOf"), (0 until arr.length()).map { Game.fromJson(arr.getJSONObject(it)) })
        }
    }
}

/** Reads the Texas Lottery's scratchoff.csv. */
object TexasCsv {
    fun parse(text: String): Snapshot {
        val lines = text.lines()
        val asOf = Regex("as of\\s+([0-9/]+)", RegexOption.IGNORE_CASE).find(lines.firstOrNull() ?: "")?.groupValues?.get(1) ?: ""
        val headerAt = lines.indexOfFirst { it.contains("Game Number") }
        if (headerAt < 0) error("no header")
        val header = split(lines[headerAt])
        fun col(n: String) = header.indexOfFirst { it.equals(n, true) }
        val cNum = col("Game Number"); val cName = col("Game Name"); val cClose = col("Game Close Date")
        val cPrice = col("Ticket Price"); val cLevel = col("Prize Level")
        val cTotal = col("Total Prizes in Level"); val cClaimed = col("Prizes Claimed")

        class Acc(val num: Int, val name: String, val price: Double, val close: String) {
            val prizes = mutableListOf<Prize>(); var total = 0L; var claimed = 0L
        }
        val games = LinkedHashMap<Int, Acc>()
        for (line in lines.drop(headerAt + 1)) {
            if (line.isBlank()) continue
            val c = split(line)
            fun at(i: Int) = if (i in c.indices) c[i].trim() else ""
            val num = at(cNum).toIntOrNull() ?: continue
            val g = games.getOrPut(num) { Acc(num, at(cName), money(at(cPrice)) ?: 0.0, at(cClose)) }
            val level = at(cLevel)
            val total = count(at(cTotal)); val claimed = count(at(cClaimed))
            if (level.equals("TOTAL", true)) {
                g.total = total; g.claimed = claimed
            } else {
                g.prizes.add(Prize(level, money(level), total, claimed))
            }
        }
        if (games.size < 5) error("too few games")
        return Snapshot(asOf, games.values.map { a ->
            val ps = a.prizes.sortedByDescending { it.value ?: 0.0 }
            Game(
                a.num, a.name, a.price, a.close, null, null, null, Game.imageFor(a.num), null, ps,
                if (a.total > 0) a.total else ps.sumOf { it.total },
                if (a.total > 0) a.claimed else ps.sumOf { it.claimed }
            )
        })
    }

    private fun money(s: String): Double? = s.replace("$", "").replace(",", "").trim().toDoubleOrNull()
    private fun count(s: String): Long {
        val t = s.replace(",", "").trim()
        return if (t.startsWith("-")) 0 else t.toDoubleOrNull()?.toLong() ?: 0
    }

    /** Splits one CSV line, honoring quotes. */
    fun split(line: String): List<String> {
        val out = mutableListOf<String>(); val sb = StringBuilder(); var q = false; var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                q && ch == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                ch == '"' -> q = !q
                ch == ',' && !q -> { out += sb.toString(); sb.clear() }
                else -> sb.append(ch)
            }
            i++
        }
        out += sb.toString()
        return out
    }
}

object Fmt {
    fun money(v: Double): String {
        val whole = v == Math.floor(v)
        return if (whole) "$" + String.format(Locale.US, "%,d", v.toLong()) else "$" + String.format(Locale.US, "%,.2f", v)
    }

    fun big(v: Double): String = when {
        v >= 1_000_000 -> trim(v / 1_000_000) + "M"
        v >= 10_000 -> trim(v / 1_000) + "K"
        else -> String.format(Locale.US, "%,d", Math.round(v))
    }

    fun oneIn(v: Double): String = "1 in " + if (v < 100) String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.') else big(v)

    fun cents(r: Double): String = "${Math.round(r * 100)}¢"

    fun count(v: Long): String = String.format(Locale.US, "%,d", v)

    fun prizeLabel(p: Prize): String = p.value?.let { money(it) } ?: p.label

    fun shortPrize(v: Double): String = if (v >= 10_000) "$" + big(v) else money(v)

    fun date(s: String): String {
        val t = Game.parseDate(s) ?: return s
        return SimpleDateFormat("MMM d, yyyy", Locale.US).format(java.util.Date(t))
    }

    private fun trim(x: Double): String = String.format(Locale.US, "%.1f", x).removeSuffix(".0")
}
