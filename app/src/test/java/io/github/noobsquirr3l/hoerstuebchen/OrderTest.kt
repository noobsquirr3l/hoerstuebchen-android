package io.github.noobsquirr3l.hoerstuebchen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Dieselben Titelmuster wie in test_order.py von Hörstübchen Desktop. */
class OrderTest {
    private fun order(vararg entries: Pair<String, String>) =
        inListeningOrder(entries.map { (published, title) -> Episode(title, title, published, 1, "", "") }).map { it.title }

    @Test fun seriesPublishedBackwards() = assertEquals(
        listOf("The Cruise (1/3): A", "The Cruise (2/3): B", "The Cruise (3/3): C"),
        order("2022-03-04T08:16" to "The Cruise (1/3): A", "2022-03-04T08:14" to "The Cruise (2/3): B",
            "2022-03-04T08:12" to "The Cruise (3/3): C"))

    @Test fun seriesStaysTogether() = assertEquals(
        listOf("Danach", "Timm Thaler (1/2)", "Timm Thaler (2/2)", "Dazwischen", "Davor"),
        order("2026-01-01" to "Davor", "2026-01-02" to "Timm Thaler (1/2)", "2026-01-03" to "Dazwischen",
            "2026-01-04" to "Timm Thaler (2/2)", "2026-01-05" to "Danach"))

    @Test fun sameTimeAndDifferentSubtitles() = assertEquals(listOf("(1/3)", "(2/3)", "(3/3)"),
        order("2026-10-21" to "Der Kopflose Reiter – Der Fluch (3/3)",
            "2026-10-21" to "Der Kopflose Reiter - Hans Jagenteufel (1/3)",
            "2026-10-21" to "Der Kopflose Reiter – Die Moosleute (2/3)").map { it.takeLast(5) })

    @Test fun everyPartWithItsOwnTitle() = assertEquals(
        listOf("Der Meisterdieb (3/9)", "Totale Krise (5/9)", "Der Gedanken-Knacker (7/9)"),
        order("2026-05-20" to "Der Gedanken-Knacker (7/9)", "2025-04-12" to "Totale Krise (5/9)",
            "2025-04-12" to "Der Meisterdieb (3/9)"))

    @Test fun seasonsAndDoubleParts() {
        assertEquals(listOf("A", "B", "C", "D"),
            order("2023-07-07" to "CLUB (S03E02): B", "2023-07-06" to "CLUB (S03E01): A",
                "2024-07-17" to "CLUB (S04E02): D", "2024-07-16" to "CLUB (S04E01): C").map { it.takeLast(1) })
        assertEquals(listOf("Schatzinsel (Teil 3+4)", "Schatzinsel (Teil 5+6)"),
            order("2026-07-19" to "Schatzinsel (Teil 5+6)", "2026-07-12" to "Schatzinsel (Teil 3+4)"))
    }

    @Test fun repeatedSeriesAndNumbersThatAreNoParts() {
        assertEquals(listOf("Dracula (1/2)", "Dracula (2/2)", "Dracula (1/2)", "Dracula (2/2)"),
            order("2020-01-01" to "Dracula (1/2)", "2020-01-02" to "Dracula (2/2)",
                "2024-01-01" to "Dracula (1/2)", "2024-01-02" to "Dracula (2/2)"))
        assertNull(partOf("Der tragische Flug 93 (9/11 Deep Dive 3)"))
        assertNull(partOf("40 Jahre Tschernobyl"))
    }
}
