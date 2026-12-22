package app.tally.scratch

/** Works out which game a ticket belongs to from the words read off a photo of it. */
object Matcher {
    private val nonWord = Regex("[^A-Z0-9$ ]")
    private val space = Regex("\\s+")

    fun words(s: String): List<String> =
        s.uppercase().replace("’", "'").replace("'", "").replace(nonWord, " ").split(space).filter { it.isNotBlank() }

    /** Best guesses, most likely first. Each comes with a score; 1.0 or more is a sure match. */
    fun match(text: String, games: List<Game>): List<Pair<Game, Double>> {
        if (text.isBlank() || games.isEmpty()) return emptyList()
        val upper = text.uppercase()
        val tw = words(text)
        val tset = tw.toSet()
        val joined = " " + tw.joinToString(" ") + " "
        val scores = HashMap<Int, Double>()

        // Game numbers: printed as "GAME NO. 2753" or as the start of the ticket number "2753-0123456-012".
        val strong = Regex("(?:GAME|GAME\\s*NO\\.?|GAME\\s*#|#)\\s*(\\d{3,5})|(?<!\\d)(\\d{3,5})\\s*-\\s*\\d{5,8}")
        strong.findAll(upper).forEach { m ->
            val n = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull() ?: return@forEach
            if (games.any { it.num == n }) scores[n] = (scores[n] ?: 0.0) + 1.2
        }
        Regex("(?<![\\d,$.])(\\d{4})(?![\\d,])").findAll(upper).forEach { m ->
            val n = m.groupValues[1].toInt()
            if (games.any { it.num == n }) scores[n] = (scores[n] ?: 0.0) + 0.35
        }

        // Game names.
        for (g in games) {
            val nw = words(g.name)
            if (nw.isEmpty()) continue
            val key = nw.filter { it.length >= 2 || it.any(Char::isDigit) }
            if (key.isEmpty()) continue
            val found = key.count { it in tset }
            val frac = found.toDouble() / key.size
            var s = 0.0
            if (joined.contains(" " + nw.joinToString(" ") + " ")) s += 1.0
            else if (frac >= 0.6 && (key.size >= 2 || key[0].length >= 5)) s += frac * 0.8
            if (s > 0) scores[g.num] = (scores[g.num] ?: 0.0) + s
        }

        val byNum = games.associateBy { it.num }
        return scores.entries.filter { it.value >= 0.6 }
            .sortedByDescending { it.value }
            .take(3)
            .mapNotNull { e -> byNum[e.key]?.let { it to e.value } }
    }
}
