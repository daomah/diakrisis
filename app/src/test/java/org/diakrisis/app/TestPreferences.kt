package org.diakrisis.app

import org.junit.Assert.*
import org.junit.Test

class TestPreferences {
    private val one = Candidate("1", "a", 100, text = "Puzzle 100 4/6\n🟩🟨🟩⬜⬜")
    private val two = Candidate("2", "b", 99, text = "Puzzle 103 3/6\n⬜🟩🟩🟨🟨")
    private val three = Candidate("3", "a", 98, text = "Botanical gardens")
    private val all = listOf(one, two, three)

    @Test
    fun repeatedFormatsYieldToDifferentWorkByTheSamePerson() {
        val picks = edition(2, emptyList(), all, setOf("a", "b"), emptyMap(), emptyMap(), 100)
        assertEquals(listOf("1", "3"), picks.map { it.id })
        assertEquals(templateShape("Steps 4300 of 8000"), templateShape("Steps 4521 of 7000"))
        assertNull(templateShape("An ordinary morning"))
    }

    @Test
    fun preferenceScopesStaySeparate() {
        fun score(reason: Reason, value: String = "") =
            Feedback(listOf(less("1", reason, value)), all)
        assertTrue(score(Reason.Format).factor(two) < 1)
        assertEquals(1.0, score(Reason.Format).factor(three), 0.0)
        assertTrue(score(Reason.Author, "a").factor(three) < 1)
        assertEquals(1.0, score(Reason.Author, "a").factor(two), 0.0)
        assertTrue(score(Reason.Topic, "gardens").factor(three) < 1)
        assertTrue(score(Reason.Seen).excluded(one.copy(id = "copy")))
        assertFalse(score(Reason.Seen).excluded(two))
    }

    @Test
    fun curatorFeedbackOnlyChangesTheChosenCuratorsInfluence() {
        fun first(prefs: List<LocalAction>) =
            edition(
                    1,
                    emptyList(),
                    listOf(one, three),
                    emptySet(),
                    emptyMap(),
                    mapOf("ana" to mapOf("1" to 4), "max" to mapOf("3" to 2)),
                    100,
                    trusted = setOf("ana", "max"),
                    preferences = prefs,
                )
                .single()
                .curator
        assertEquals("ana", first(emptyList()))
        assertEquals("max", first(listOf(less("1", Reason.Curator, "ana"))))
    }

    @Test
    fun extensionlessMediaRequiresImageMetadata() {
        val url = "https://media.example.org/hash"
        assertEquals(
            setOf(url),
            declaredImages(arrayOf(arrayOf("imeta", "url $url", "m image/png"))),
        )
        assertTrue(declaredImages(arrayOf(arrayOf("imeta", "url $url", "m text/html"))).isEmpty())
    }
}
