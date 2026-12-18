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

    @Test
    fun readsBeyondTheFirstHundredAndRotatesLargeLists() {
        val people = (1..1500).map { it.toString(16).padStart(64, '0') }
        val sample = people.take(669)
        val batches = authorBatches(sample, 0)
        assertEquals(3, batches.size)
        assertEquals(sample, batches.flatten())
        for (kind in listOf(1, 3, 30023)) {
            val queried =
                batches
                    .flatMap(::postFilters)
                    .filter { it.kinds == listOf(kind) }
                    .flatMap { it.authors.orEmpty() }
            assertEquals(sample, queried)
        }
        assertEquals(sample.toSet(), authorBatches(sample, 79).flatten().toSet())
        assertEquals(
            people.toSet(),
            listOf(0, 720, 1440).flatMap { authorBatches(people, it).flatten() }.toSet(),
        )
        assertEquals(720, authorBatches(people, 0).flatten().size)
    }

    @Test
    fun importRequestsBothPublicRecordsForOneIdentity() {
        val filters = seedFilters(zero)
        assertEquals(listOf(3, 10002), filters.flatMap { it.kinds.orEmpty() })
        assertTrue(filters.all { it.authors == listOf(zero) && it.limit == 1 })
    }

    @Test
    fun markdownRetainsImageOrderAndHighlightPositions() {
        val url = "https://example.org/image.jpg"
        val article =
            markdown(
                "Before\n\n![one]($url)\n\nBetween\n\n![two]($url)\n\nAfter",
                listOf("After"),
                19,
            )
        val body = article.body
        val images = body.getStringAnnotations("image", 0, body.length)
        assertEquals(listOf(url, url), images.map { it.item })
        assertTrue(body.text.substring(0, images[0].start).contains("Before"))
        assertTrue(body.text.substring(images[0].end, images[1].start).contains("Between"))
        val tail = body.subSequence(images[1].end, body.length)
        val highlight = tail.spanStyles.single { it.item.background == Ink.halo }
        assertEquals("After", tail.text.substring(highlight.start, highlight.end))
    }

    @Test
    fun coldStartDoesNotFetchFollowGraphs() {
        val follows = List(1917) { it.toString(16).padStart(64, '0') }
        val batches = authorBatches(follows, 0)
        val cold = batches.flatMap { postFilters(it, false) }
        assertEquals(setOf(1, 30023), cold.flatMap { it.kinds.orEmpty() }.toSet())
        assertEquals(720, cold.flatMap { it.authors.orEmpty() }.distinct().size)
        assertEquals(
            follows.toSet(),
            listOf(0, 720, 1440).flatMap { authorBatches(follows, it).flatten() }.toSet(),
        )
    }

    @Test
    fun sensitiveLabels() {
        fun flagged(text: String, vararg tags: Array<String>) =
            Event(zero, zero, 1, 1, arrayOf(*tags), text, "").sensitive()
        assertTrue(flagged("example #NSFW"))
        assertTrue(flagged("", arrayOf("content-warning")))
        assertTrue(flagged("", arrayOf("t", "Nsfw")))
        assertFalse(flagged("ordinary text"))
    }

    @Test
    fun buildTimesSeparateSchedulingFromNetworkAndEnrichment() {
        val result = buildDetails(1000, 3000, 3500, 6000, 7000, 9500)
        assertTrue(result.contains("Waiting to start · 2.0 s"))
        val queued = buildDetails(1000, 3000, 3500, 6000, 7000, 9500, 1500)
        assertTrue(queued.contains("Waiting to start · 0.5 s"))
        assertTrue(queued.contains("Waiting for another build · 1.5 s"))
        assertTrue(queued.contains("List ready · 6.0 s"))
        assertTrue(result.contains("Fetching and verifying · 2.5 s"))
        assertTrue(result.contains("List ready · 6.0 s"))
        assertTrue(result.contains("Names and quotes afterward · 2.5 s"))
        assertFalse(buildDetails(-1, 3000, 3500, 6000, 7000, 9500).contains("Waiting"))
    }

    @Test
    fun reconcileAndSkipConsumedSlot() {
        val clock = ZonedDateTime.parse("2026-01-01T10:00:00Z")
        val now = clock.toEpochSecond()
        val next = Schedule().next(clock)
        assertEquals(next, slotForBuild(Schedule(), clock, now - 1, 0))
        assertNull(slotForBuild(Schedule(), clock, next, 0))
        assertNull(slotForBuild(Schedule(), clock, now - 1, next))
        assertEquals(now, slotForBuild(Schedule(), clock, now - 1, now))
        assertNull(slotForBuild(Schedule(), clock, now, now))
        assertNull(slotForBuild(Schedule(), clock.plusHours(10), next, next))
        assertEquals(next, Schedule().pending(now - 1, clock))
        assertNull(Schedule().pending(0, clock))
    }

    @Test
    fun sourceOffsetsAndLinks() {
        val raw = "> first **repeat**\n\n- second repeat [site](https://example.org)"
        val a = markdown(raw, emptyList(), 18)
        val second = a.body.text.lastIndexOf("repeat")
        val quote = a.positions.select(second, second + 6)!!
        assertEquals(raw.lastIndexOf("repeat"), quote.start)
        val anchored =
            LocalAction(
                9802,
                "[]",
                quote.text,
                "id",
                quoteStart = quote.start,
                quoteEnd = quote.end,
            )
        val restored = markdown(raw, emptyList(), 22, listOf(anchored))
        assertEquals(
            second,
            restored.body.spanStyles.single { it.item.background == Ink.halo }.start,
        )
        assertEquals(
            "https://example.org",
            a.body.getStringAnnotations("url", 0, a.body.length).single().item,
        )
        assertFalse(webLink("javascript:alert(1)"))
        assertEquals("https://example.org/a", webUrls("Go https://example.org/a.").single().second)
    }

    @Test
    fun rankAuthorAndTopicsButAllowRepeatedAuthors() {
        val earlier =
            Candidate("kept", "writer", now - 100, false, "orchards pruning heritage apples")
        val a = Candidate("a", "writer", now - 20, false, "public libraries")
        val b = Candidate("b", "writer", now - 21, false, "wildflower meadows")
        val other = Candidate("c", "new", now, false, "nothing here")
        val related = Candidate("d", "new", now - 10, false, "heritage apples orchards")
        val cards =
            edition(
                4,
                emptyList(),
                listOf(earlier, other, a, b, related),
                setOf("writer", "new"),
                mapOf("kept" to 4),
                emptyMap(),
                now,
                setOf("kept"),
            )
        assertEquals("c", cards.last().id)
        assertTrue(cards.first { it.id == "d" }.why.contains("apples"))
        assertTrue(cards.take(3).count { it.id in listOf("a", "b") } == 2)
    }

    @Test
    fun differentNotesCanConnectCurators() {
        val saved = Candidate("s", "a", now, false, "apple orchard pruning")
        val related = Candidate("r", "b", now, false, "apple orchard seeds")
        val other = Candidate("o", "c", now, false, "Other things")
        val result =
            edition(
                3,
                emptyList(),
                listOf(saved, related, other),
                emptySet(),
                mapOf("s" to 4),
                mapOf("person" to mapOf("r" to 3, "o" to 4)),
                now,
                setOf("s"),
                mapOf("person" to "Max"),
            )
        assertTrue(result.single { it.id == "o" }.why.contains("Max highlighted"))
    }

    @Test
    fun similarStoriesAndGreetingsMoveDown() {
        val items =
            listOf(
                    "apples orchards harvest gardens autumn trees",
                    "apples orchards harvest gardens autumn trees",
                    "walking routes",
                    "GM!",
                )
                .mapIndexed { i, text -> Candidate(i.toString(), "writer", now - i, false, text) }
        assertEquals(
            listOf("0", "2", "3", "1"),
            edition(4, emptyList(), items, setOf("writer"), emptyMap(), emptyMap(), now).map {
                it.id
            },
        )
    }

    @Test
    fun previewsRejectPrivateDestinationsAndNonWebContent() {
        for (link in
            listOf(
                "http://example.org",
                "https://localhost",
                "https://127.0.0.1",
                "https://[::1]",
                "https://a.local",
                "https://example.org:9000",
                "https://example.org/x.jpg",
                "https://name@example.org/page",
                "file:///example",
            )) assertFalse(link, previewable(link))
        for (ip in
            listOf(
                "127.0.0.1",
                "::1",
                "10.0.0.1",
                "192.168.0.1",
                "169.254.169.254",
                "100.64.0.1",
                "fc00::1",
                "fe80::2",
            )) assertFalse(ip, publicAddress(java.net.InetAddress.getByName(ip)))
        assertTrue(previewable("https://example.org/article"))
    }

    @Test
    fun sourceAndRecencyAreSpecificToTheCard() {
        val sources =
            Sources(
                mapOf(
                    Source("amy@example.org") to setOf("alice"),
                    Source("Bob's pack") to setOf("bob"),
                )
            )
        val items =
            listOf(
                Candidate("a", "alice", now - 60),
                Candidate("b", "bob", now - 120),
                Candidate("c", "unrelated", now),
            )
        val cards =
            edition(
                2,
                emptyList(),
                items,
                setOf("alice", "bob"),
                emptyMap(),
                emptyMap(),
                now,
                sources = sources,
            )
        assertTrue(cards.first().why.contains("amy@example.org"))
        assertFalse(cards.first().why.contains("Bob's pack"))
        assertTrue(cards.last().why.contains("Bob's pack"))
        assertTrue(cards.last().why.contains("#2 of 2"))
    }

    @Test
    fun overdueMorningIsRecoveredWithoutUsingEvening() {
        val clock = ZonedDateTime.parse("2026-12-18T08:30:00Z")
        val schedule = Schedule()
        val morning = clock.withHour(7).withMinute(0).toEpochSecond()
        val evening = morning + 43200
        val last = morning - 43200
        assertEquals(morning, schedule.pending(last, clock))
        assertEquals(morning, slotForBuild(schedule, clock, last, 0))
        assertEquals(last, slotForBuild(schedule, clock, last, 0, true))
        assertEquals(evening, schedule.pending(morning, clock))
        assertEquals(morning, schedule.pending(effectiveSlot(morning, true), clock))
        assertEquals(evening, schedule.pending(last, clock, morning + 1))
        assertEquals(morning, schedule.pending(last - 7 * 86400, clock))
        assertEquals(evening, schedule.pending(last, clock.withHour(20)))
    }

    @Test
    fun earlyBuildConsumesOnlyTheNextTimeAcrossDst() {
        val night = ZonedDateTime.parse("2026-03-28T22:00:00+01:00[Europe/Paris]")
        val clock = night.plusDays(1).withHour(7)
        val morning = clock.toEpochSecond()
        val previous = night.withHour(19).toEpochSecond()
        assertEquals(morning, slotForBuild(Schedule(), night, previous, 0))
        assertEquals(morning, Schedule().pending(previous, clock))
        assertNull(slotForBuild(Schedule(), night, morning, 0))
        assertEquals(clock.withHour(19).toEpochSecond(), Schedule().pending(morning, night))
    }
}
