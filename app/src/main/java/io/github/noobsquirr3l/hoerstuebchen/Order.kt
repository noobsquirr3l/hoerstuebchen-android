package io.github.noobsquirr3l.hoerstuebchen

/** Hörreihenfolge, übernommen aus Hörstübchen Desktop (dort in_listening_order). */

/** [total] ist die Gesamtzahl der Teile, bei Staffeln SEASONS, sonst null. */
data class Part(val name: String, val total: Int?, val season: Int, val number: Int)

private const val SEASONS = -1
private val seasonPattern = Regex("""\bS(\d{1,4})\s*E(\d{1,6})\b""", RegexOption.IGNORE_CASE)
private val ofTotalPattern =
    Regex("""\((?:Teil|Folge)?\s*(\d{1,6})\s*(?:/|von)\s*(\d{1,6})\)""", RegexOption.IGNORE_CASE)
private val singlePattern =
    Regex("""\((?:Teil\s*)?(\d{1,2})(?:\s*\+\s*\d+)?\)|\bTeil\s+(\d{1,6})""", RegexOption.IGNORE_CASE)
private val notLetters = Regex("""[^\p{L}\p{N}_]+""")

fun partOf(title: String): Part? {
    seasonPattern.find(title)?.let {
        return Part(title.take(it.range.first), SEASONS, it.groupValues[1].toInt(), it.groupValues[2].toInt())
    }
    ofTotalPattern.find(title)?.let {
        val number = it.groupValues[1].toInt()
        val total = it.groupValues[2].toInt()
        if (number in 1..total) return Part(title.take(it.range.first), total, 0, number)
    }
    singlePattern.find(title)?.let {
        val name = title.take(it.range.first)
        if (name.isNotBlank()) {
            return Part(name, null, 0, it.groupValues[1].ifEmpty { it.groupValues[2] }.toInt())
        }
    }
    return null
}

private class Entry(val name: String, val part: Part, val episode: Episode)

/** Fasst Teile mit gleichem Schlüssel zusammen; ein doppelter Teil beginnt eine neue Reihe. */
private fun collectSeries(entries: List<Entry>, keyOf: (Entry) -> Any): List<MutableList<Entry>> {
    val series = mutableListOf<MutableList<Entry>>()
    val open = HashMap<Any, MutableList<Entry>>()
    for (entry in entries) {
        val key = keyOf(entry)
        var current = open[key]
        val known = current?.any { it.part.season == entry.part.season && it.part.number == entry.part.number }
        if (current == null || known == true) {
            current = mutableListOf()
            open[key] = current
            series.add(current)
        }
        current.add(entry)
    }
    return series
}

/** Neuestes zuerst, aber Mehrteiler und Staffeln bleiben zusammen und laufen 1, 2, 3 … */
fun inListeningOrder(episodes: Collection<Episode>): List<Episode> {
    val blocks = mutableListOf<List<Episode>>()
    var parts = mutableListOf<Entry>()
    for (episode in episodes.sortedBy { it.published }) {
        val part = partOf(episode.title)
        if (part == null) blocks.add(listOf(episode))
        else parts.add(Entry(part.name.replace(notLetters, " ").trim().lowercase(), part, episode))
    }
    // Erst gleicher Name, dann ähnlicher Anfang, zuletzt nur gleiche Gesamtzahl
    // (manche Reihen geben jedem Teil einen eigenen Titel).
    val passes = listOf<Pair<(Entry) -> Any, Int>>(
        Pair({ entry -> Pair(entry.name, entry.part.total) }, 2),
        Pair({ entry -> Pair(entry.name.take(10), entry.part.total) }, 2),
        Pair({ entry -> entry.part.total ?: entry.name }, 3),
    )
    for ((keyOf, smallest) in passes) {
        val leftover = mutableListOf<Entry>()
        for (series in collectSeries(parts, keyOf)) {
            if (series.size >= smallest) {
                blocks.add(series.sortedWith(compareBy({ it.part.season }, { it.part.number })).map { it.episode })
            } else {
                leftover.addAll(series)
            }
        }
        parts = leftover.sortedBy { it.episode.published }.toMutableList()
    }
    parts.forEach { blocks.add(listOf(it.episode)) }
    return blocks.sortedByDescending { block -> block.maxOf { it.published } }.flatten()
}
