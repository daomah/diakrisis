package org.diakrisis.app

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.relay.commands.toRelay.CloseCmd
import com.vitorpamplona.quartz.nip01Core.relay.commands.toRelay.ReqCmd
import com.vitorpamplona.quartz.nip01Core.relay.filters.Filter
import java.time.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TestEdition {
    val now = 1800000000L
    val notes = (1..40).map { Candidate("n$it", "author", now - it) }
    val zero = "0".repeat(64)

    @Test
    fun scheduleAndEarlyLimit() {
        val morning = ZonedDateTime.parse("2026-05-02T08:00:00+02:00[Europe/Paris]")
        val schedule = Schedule()
        val tonight = morning.withHour(19).toEpochSecond()
        assertEquals(tonight, schedule.early(morning, 0))
        assertNull(schedule.early(morning, tonight))
        assertEquals(
            morning.plusDays(1).withHour(7).toEpochSecond(),
            schedule.next(morning.withHour(19)),
        )
    }

    @Test
    fun coldStart() {
        val article = Candidate("essay", "author", now - 60, true)
        val result =
            edition(3, emptyList(), notes + article, setOf("author"), emptyMap(), emptyMap(), now)
        assertEquals(listOf("essay", "n1", "n2"), result.map { it.id })
        assertTrue(result.none { it.window })
    }

    @Test
    fun rolloverOnceAndSizeLimit() {
        val previous =
            listOf(Card("a", "", seen = true), Card("b", ""), Card("c", "", rolled = true))
        val result = edition(2, previous, notes, setOf("author"), emptyMap(), emptyMap(), now)
        assertEquals(listOf("b", "n1"), result.map { it.id })
        assertTrue(result.first().rolled)
        assertEquals(
            listOf("n1"),
            edition(2, result, emptyList(), emptySet(), emptyMap(), emptyMap(), now).map { it.id },
        )
    }

    @Test
    fun weightedWindowAndNoGlobalPopularity() {
        val mine = mapOf("shared" to 4)
        val outside = (1..6).map { Candidate("w$it", "outside", now) }
        val public =
            mapOf(
                "top" to mine,
                "medium" to (mine + outside.associate { it.id to 2 }),
                "popular" to mapOf("trend" to 4),
            )
        assertEquals(.25, overlap(mine, public.getValue("medium")), .001)
        val result =
            edition(
                25,
                emptyList(),
                notes + outside + Candidate("trend", "anon", now),
                setOf("author"),
                mine,
                public,
                now,
            )
        assertEquals(25, result.size)
        assertEquals(4, result.count { it.window })
        assertFalse(result.any { it.id == "trend" })
    }

    @Test
    fun templatePreservesAddressAndTime() {
        val event = Event(zero, zero, now, 30023, arrayOf(arrayOf("d", "article")), "text", "")
        val template = template(event, 9802, "text", 42)
        val tags = JSONArray(template.tags)
        assertEquals("a", tags.getJSONArray(0).getString(0))
        assertEquals("30023:$zero:article", tags.getJSONArray(0).getString(1))
        val restored = template.copy(tags = tags.toString())
        assertEquals(template, restored)
        assertEquals("private", restored.visibility)
        assertNull(restored.publishedEventId)
    }

    @Test
    fun rejectInvalidSignature() {
        assertFalse(Event(zero, zero, now, 1, emptyArray(), "forged", "bad").valid())
    }

    @Test
    fun onlyReadSubscriptionsPass() {
        assertTrue(allowedFrame(ReqCmd("sample", listOf(Filter(kinds = listOf(1)))).toJson()))
        assertTrue(allowedFrame(CloseCmd("sample").toJson()))
        assertFalse(allowedFrame("""["EVENT",{}]"""))
        assertFalse(allowedFrame("""["AUTH",{}]"""))
    }

    @Test
    fun bundledSocketFactoryLoads() {
        assertSame(transport(), transport())
    }

    @Test
    fun starterPackReferencesDecode() {
        val lines = java.io.File("src/main/assets/packs.txt").readLines()
        assertTrue(lines.isNotEmpty())
        lines.forEach {
            assertEquals(
                39089,
                com.vitorpamplona.quartz.nip19Bech32.entities.NAddress.parse(it)?.kind,
            )
        }
    }

    @Test
    fun markdownIsInert() {
        val article =
            markdown(
                "# Heading\n\n**Word**\n\n![caption](https://example.org/photo)\n\nnostr:npub1abc",
                listOf("Word"),
                18,
            )
        assertEquals(listOf("https://example.org/photo"), article.images)
        assertTrue(article.body.text.contains("Heading"))
        assertTrue("nostr:npub1abc" in article.links)
    }
}
