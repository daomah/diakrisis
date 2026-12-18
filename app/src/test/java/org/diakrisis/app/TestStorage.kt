package org.diakrisis.app

import android.app.Activity
import android.content.Intent
import androidx.room.Room
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TestStorage {
    private val db by lazy {
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), Library::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun close() {
        db.close()
    }

    @Test
    fun manualRequestModesBuildWithoutForegroundServices() {
        for (priority in listOf(false, true)) {
            val work = manualWork(priority)
            assertTrue("manual" in work.tags)
        }
    }

    @Test
    fun launchWithOfflineEdition() {
        val app = RuntimeEnvironment.getApplication()
        val store = Library.open(app).store()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            store.replace(Issue(10, 10, 25), emptyList())
        }
        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            controller.setup()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(controller.get().window.decorView.isShown)
            val model =
                androidx.lifecycle.ViewModelProvider(controller.get())[ReadingModel::class.java]
            model.article.value = Event(child, key, 2, 30023, emptyArray(), "Article", "")
            controller.recreate()
            val restored =
                androidx.lifecycle.ViewModelProvider(controller.get())[ReadingModel::class.java]
            assertEquals(child, restored.article.value?.id)
        }
    }

    @Test
    fun privateTemplatesSurvivePruningAndEdits() {
        val s = db.store()
        val original = LocalAction(7, "[[\"e\",\"event\"]]", "❤", "event", createdAt = 42)
        s.save(original)
        assertEquals(original, s.actions().single())
        val edited = original.copy(content = "⭐")
        s.save(edited)
        s.prune(Long.MAX_VALUE)
        assertEquals(edited, s.actions().single())
        s.delete(edited)
        assertTrue(s.actions().isEmpty())
    }

    @Test
    fun pageStateAndEndPersistWithoutTouchingNextIssue() {
        val s = db.store()
        s.replace(Issue(10, 10, 2), listOf(Card("a", ""), Card("b", "")))
        s.reach(10, 0)
        assertEquals(listOf(true, false), s.slots().map { it.card.seen })
        s.reach(10, 1)
        s.reach(10, 2)
        assertTrue(s.slots().all { it.card.seen })
        assertEquals(s.slots().size, s.current()?.position)
        s.replace(Issue(20, 20, 2), listOf(Card("c", "")))
        s.reach(10, 0)
        assertFalse(s.slots().first().card.seen)
    }

    @Test
    fun localChangesLeaveImportedSeedAlone() {
        val s = db.store()
        s.insert(listOf(Follow("alice", "import:kind3")))
        s.change(listOf("alice", "bob"), "pack:abc")
        assertEquals(2, s.follows().size)
        assertEquals("import:kind3", s.follows().first { it.pubkey == "alice" }.source)
        s.change(listOf("bob"), "manual", true)
        assertEquals("alice", s.follows().single().pubkey)
        assertEquals(2, s.actions().size)
    }

    private val key = "ab".repeat(32)
    private val parent = "cd".repeat(32)
    private val child = "ef".repeat(32)

    @Test
    fun repliesAreNeitherPagesNorRollovers() {
        val store = db.store()
        val root = Event(parent, key, now(), 1, emptyArray(), "Root", "")
        fun note(vararg tags: Array<String>, text: String = "Reply", kind: Int = 1) =
            Event(child, key, now(), kind, arrayOf(*tags), text, "")
        val reply = note(arrayOf("e", parent, "", "reply"))
        store.replace(Issue(1, 1, 2), listOf(Card(child, "")))
        assertEquals(
            listOf(parent),
            recommend(store, listOf(root, reply), listOf(key), 2).map { it.id },
        )
        assertEquals(
            listOf(key, parent),
            note(arrayOf("e", key, "", "root"), arrayOf("e", parent, "", "reply"))
                .conversationIds(),
        )
        assertFalse(note(arrayOf("e", parent)).standalone())
        assertTrue(note(arrayOf("e", parent, "", "mention")).standalone())
        assertTrue(
            note(arrayOf("e", parent), text = "See nostr:" + NNote.create(parent)).standalone()
        )
        assertTrue(note(arrayOf("e", parent), kind = 30023).standalone())
    }

    @Test
    fun amberOnlyRequestsPublicKeyAndExplainsMissingResults() {
        assertEquals(AMBER, amberIntent().`package`)
        assertEquals("$AMBER.offline", amberIntent(true).`package`)
        assertEquals("get_public_key", amberIntent().getStringExtra("type"))
        assertEquals("nostrsigner:", amberIntent().dataString)
        for (value in listOf(key, NPub.create(key))) assertEquals(
            key,
            amberKey(Activity.RESULT_OK, Intent().putExtra("result", value)),
        )
        assertThrows(ImportProblem::class.java) { amberKey(Activity.RESULT_CANCELED, null) }
        assertThrows(ImportProblem::class.java) { amberKey(Activity.RESULT_OK, null) }
        assertThrows(ImportProblem::class.java) {
            amberKey(
                Activity.RESULT_OK,
                Intent().putExtra("rejected", true).putExtra("result", key),
            )
        }
    }

    @Test
    fun resolvesAndCachesPublicIdentityAndHints() {
        val app = RuntimeEnvironment.getApplication()
        val expected = PublicIdentity(key, listOf("wss://relay.example.org"))
        assertEquals(
            expected,
            app.identity("@Reader@Example.org") { url, _ ->
                assertEquals("https://example.org/.well-known/nostr.json?name=reader", url)
                """{"names":{"reader":"$key"},"relays":{"$key":["http://bad","wss://relay.example.org"]}}"""
                    .toByteArray()
            },
        )
        assertEquals(
            expected,
            app.identity("reader@example.org") { _, _ -> error("Unexpected network") },
        )
        assertEquals(
            key,
            app.identity("example.org") { _, _ -> """{"names":{"_":"$key"}}""".toByteArray() }.key,
        )
        assertThrows(ImportProblem::class.java) {
            app.identity("missing@example.org") { _, _ -> "{}".toByteArray() }
        }
    }

    @Test
    fun importOnlyAddsNewFollows() {
        val store = db.store()
        store.insert(listOf(Follow(key, "manual")))
        val list =
            Event(
                child,
                key,
                1,
                3,
                arrayOf(arrayOf("p", key), arrayOf("p", parent), arrayOf("p", parent)),
                "",
                "",
            )
        assertEquals(ImportSummary(2, 1), store.applySeed(list))
        assertEquals(ImportSummary(2, 0), store.applySeed(list))
        assertEquals("manual", store.follows().single { it.pubkey == key }.source)
        store.applySeed(
            Event(parent, child, 1, 3, arrayOf(arrayOf("p", parent)), "", ""),
            "reader@example.org",
        )
        val sources =
            store.sources(RuntimeEnvironment.getApplication(), store.follows(), emptyList())
        assertEquals(2, sources.forAuthor(parent).size)
        assertTrue(sources.describe(parent).contains("reader@example.org"))
        assertTrue(sources.describe(key).contains("individually"))
        store.change(listOf(parent), "manual", true)
        assertFalse(store.origins().any { it.member == parent })
    }

    @Test
    fun largeColdStartBuildsFiniteList() {
        val follows = List(1917) { it.toString(16).padStart(64, '0') }
        val posts =
            List(720) { i ->
                Event(
                    (i + 5000).toString(16).padStart(64, '0'),
                    follows[i],
                    now() - i,
                    1,
                    emptyArray(),
                    "A post",
                    "",
                )
            }
        val graph = Event(child, key, 1, 3, follows.map { arrayOf("p", it) }.toTypedArray(), "", "")
        val result = recommend(db.store(), posts + graph, follows, 25)
        assertEquals(posts.take(25).map { it.id }, result.map { it.id })
        assertTrue(result.none { it.window })
    }

    @Test
    fun historySurvivesRepeatedBuilds() {
        val s = db.store()
        val posts =
            (1..6).map { Event("a".repeat(63) + it, key, now() - it, 1, emptyArray(), "hello", "") }
        fun build(i: Long): List<Card> {
            val cards = recommend(s, posts, listOf(key), 2)
            s.replace(Issue(i, i, 2), cards)
            return cards
        }
        val one = build(1)
        s.reach(1, 0)
        val two = build(2)
        assertEquals(one.last().id, two.first().id)
        assertTrue(two.first().rolled)
        for (i in 3L..4L) assertTrue(build(i).none { c -> one.any { it.id == c.id } })
        s.prune(4)
        assertEquals(s.slots().map { it.card.id }.toSet(), s.history().toSet())
    }

    @Test
    fun upgradeRealV1Schema() {
        val app = RuntimeEnvironment.getApplication()
        val name = "legacy.db"
        val schema =
            org.json
                .JSONObject(java.io.File("schemas/org.diakrisis.app.Library/1.json").readText())
                .getJSONObject("database")
                .getJSONArray("entities")
        app.openOrCreateDatabase(name, 0, null).use { sql ->
            for (i in 0 until schema.length()) {
                val row = schema.getJSONObject(i)
                sql.execSQL(
                    row.getString("createSql").replace("\${TABLE_NAME}", row.getString("tableName"))
                )
            }
            sql.execSQL("INSERT INTO Issue VALUES (1,1,2,1)")
            sql.execSQL("INSERT INTO Slot VALUES(0,'a','',0,0,1)")
            sql.execSQL("INSERT INTO Follow VALUES('author','manual',2)")
            sql.execSQL(
                """INSERT INTO LocalAction VALUES(30003,'[["d","Later"],["e","a"]]','','a',null,'manual',42,'keep','private',null,1)"""
            )
            sql.execSQL(
                """INSERT INTO Cached VALUES('a','{"kind":1,"pubkey":"author","created_at":12,"tags":[]}','wss://example.org',1)"""
            )
            sql.version = 1
        }
        Room.databaseBuilder(app, Library::class.java, name)
            .addMigrations(upgrade1, upgrade2, upgrade3, upgrade4, upgrade5, upgrade6)
            .allowMainThreadQueries()
            .build()
            .let {
                val s = it.store()
                assertEquals(listOf("a"), s.history())
                assertEquals("a", s.finished().single().ids)
                assertEquals(12L, s.forAuthors(listOf(1), listOf("author")).single().createdAt)
                assertEquals("author", s.follows().single().pubkey)
                val save = s.actions().single()
                assertEquals("keep", save.localId)
                assertEquals(42L, save.createdAt)
                assertEquals("Later", s.sets().single().title)
                s.save(save.copy(completed = true))
                assertTrue(s.actions().single().completed)
                assertEquals(3, weights[s.actions().single().kind])
                s.save(template(Event(child, key, 1, 1, emptyArray(), "", ""), 30003, "", 2))
                assertEquals(4, org.json.JSONArray(s.sets().single().tags).length())
                s.delete(save)
                assertEquals(3, org.json.JSONArray(s.sets().single().tags).length())
                it.close()
            }
    }

    @Test
    fun legacyMatchesAreNeverAttributedToAnUnconfirmedImport() {
        val app = RuntimeEnvironment.getApplication()
        val s = db.store()
        s.insert(listOf(Follow(parent, "import:kind3")))
        val event = Event(child, key, 1, 3, arrayOf(arrayOf("p", parent)), "", "a".repeat(128))
        s.cache(listOf(Cached(child, event.toJson(), "wss://example.org", 1, 3, key, 1, "[]")))
        app.prefs().edit().putString("old@example.org", key).apply()
        val matches = s.sources(app, s.follows(), emptyList()).forAuthor(parent)
        assertTrue(matches.any { it.possible && "old@example.org" in it.title })
        assertTrue(matches.any { "unknown" in it.title })
        assertTrue(s.origins().isEmpty())
        assertEquals(ImportSummary(1, 0), s.applySeed(event, "old@example.org"))
        assertFalse(s.sources(app, s.follows(), emptyList()).forAuthor(parent).single().possible)
    }

    @Test
    fun legacyNpubRequiresBothMatchingTimeAndWholeBatch() {
        val app = RuntimeEnvironment.getApplication()
        val s = db.store()
        s.insert(listOf(Follow(parent, "import:kind3", 50), Follow(child, "import:kind3", 50)))
        val event =
            Event(
                child,
                key,
                1,
                3,
                arrayOf(arrayOf("p", parent), arrayOf("p", child)),
                "",
                "a".repeat(128),
            )
        val row = Cached(child, event.toJson(), "wss://example.org", 1, 3, key, 1, "[]")
        fun suggestions() =
            s.sources(app, s.follows(), emptyList()).forAuthor(parent).filter { it.possible }
        s.cache(listOf(row))
        assertTrue(suggestions().isEmpty())
        s.cache(listOf(row.copy(fetched = 48)))
        assertEquals(NPub.create(key), suggestions().single().owner)
        s.insert(listOf(Follow(key, "import:kind3", 50)))
        assertTrue(suggestions().isEmpty())
    }

    @Test
    fun testBuildSkipsRolloverAndRejectsStalePageEvents() {
        val store = db.store()
        val posts =
            (1..6).map { Event("a".repeat(63) + it, key, now() - it, 1, emptyArray(), "hello", "") }
        val slot = now() + 3600
        val clock = java.time.ZonedDateTime.now()
        assertNull(slotForBuild(Schedule(), clock, slot, 0))
        assertNull(slotForBuild(Schedule(), clock, slot, slot, true))
        assertNull(slotForBuild(Schedule(), clock, 0, 0, true))
        for (build in 1L..3L) {
            assertEquals(slot, slotForBuild(Schedule(), clock, slot, 0, true))
            val cards = recommend(store, posts, listOf(key), 2, testList = true)
            assertEquals(2, cards.size)
            assertTrue(cards.none { it.rolled || it.id in store.history() })
            store.replace(Issue(slot, build, 2, testList = true), cards)
            store.reach(build - 1, 1)
            assertEquals(0, store.current()!!.position)
            assertTrue(store.slots().none { it.card.seen })
        }
        assertTrue(store.history().isEmpty())
        assertTrue(recommend(store, posts, listOf(key), 2).none { it.rolled })
        assertNull(slotForBuild(Schedule(), clock, slot, 0))
    }

    @Test
    fun boundedCuratorsRespectCutoffAndLatestLists() {
        val store = db.store()
        fun row(id: String, kind: Int, time: Long, tags: String) =
            Cached(id, "opaque", "wss://example.org", time, kind, key, time, tags)
        store.cache(
            listOf(
                row("old", 7, 1, """[["e","ancient"]]"""),
                row("first", 30003, 12, """[["d","a"],["e","removed"]]"""),
                row("latest", 30003, 13, """[["d","a"],["e","kept"]]"""),
                row("new", 9802, 15, """[["a","article"]]"""),
            )
        )
        assertEquals(
            mapOf("kept" to 3, "post" to 4),
            store.curatorSignals(listOf(key), mapOf("article" to "post"), 10)[key],
        )
    }

    @Test
    fun reportIsBoundedAndUsesFixedFields() {
        val report = BuildReport()
        repeat(30) { report.record(Phase.Posts, Outcome.Timeout, 77, 3) }
        assertEquals(24, report.render().lines().drop(1).size)
        assertTrue(
            report.render().lines().drop(1).all { it == "Posts · Timeout · 77 ms · 3 events" }
        )
    }

    @Test
    fun manageOverlappingSourcesAndKeepPrivateData() {
        val store = db.store()
        val app = RuntimeEnvironment.getApplication()
        val extra = "11".repeat(32)
        val other = "22".repeat(32)
        fun list(owner: String, vararg keys: String) =
            Event(child, owner, 1, 3, keys.map { arrayOf("p", it) }.toTypedArray(), "", "")
        store.insert(listOf(Follow(extra, "manual"), Follow(other, "import:kind3")))
        store.applySeed(list(key, extra, key, parent), "me@example.org")
        store.applySeed(list(child, parent, child), "other@example.org")
        fun sources() = store.sources(app, store.follows(), emptyList())
        val onlyMine = sources().enabled(setOf(NPub.create(child), "manual", "legacy"))
        assertEquals(setOf(extra, key, parent), onlyMine.keys)
        assertEquals(
            setOf("me@example.org"),
            onlyMine.forAuthor(parent).map { it.title.substringBefore(" ·") }.toSet(),
        )
        store.save(LocalAction(7, "[]", "+", parent))
        store.refreshSeed(list(key, key, extra))
        assertEquals(
            setOf(child),
            store.origins().filter { it.member == parent }.map { it.owner }.toSet(),
        )
        assertEquals(1, store.removeSeed(key))
        assertEquals(setOf(extra, parent, child, other), store.follows().map { it.pubkey }.toSet())
        assertEquals(2, store.removeSeed(child))
        assertEquals(setOf(extra, other), store.follows().map { it.pubkey }.toSet())
        assertEquals(1, store.actions().size)
    }

    @Test
    fun resetExcludesEarlierActionsWithoutDeletingThem() {
        val store = db.store()
        store.save(LocalAction(7, "[]", "+", parent, createdAt = 50))
        val posts =
            listOf(
                Event(parent, key, 50, 1, emptyArray(), "one", ""),
                Event(child, key, 51, 1, emptyArray(), "two", ""),
            )
        val before = recommend(store, posts, listOf(key), 2)
        val after = recommend(store, posts, listOf(key), 2, resetAt = 50)
        assertTrue(before.first().why.contains("acted on"))
        assertFalse(after.first().why.contains("acted on"))
        assertEquals(1, store.actions().size)
    }

    @Test
    fun coldCacheSkipsInactiveAuthorsButKeepsRolloverAndPersonalizedContext() {
        val store = db.store()
        val posts =
            (1..5).map {
                Event(
                    it.toString(16).padStart(64, '0'),
                    if (it < 3) key else parent,
                    now() - it,
                    1,
                    emptyArray(),
                    "A long post about different topics $it",
                    "a".repeat(128),
                )
            }
        store.cache(
            posts.map {
                Cached(
                    it.id,
                    it.toJson(),
                    "wss://example.org",
                    now(),
                    it.kind,
                    it.pubKey,
                    it.createdAt,
                    "[]",
                )
            }
        )
        store.replace(Issue(100, 100, 3), listOf(Card(posts.last().id, "carried")))
        val active = listOf(key)
        val cold = store.forRanking(active, 0)
        assertEquals(3, cold.size)
        val expected = recommend(store, posts, active, 3)
        assertEquals(expected.map { it.id }, recommend(store, cold, active, 3).map { it.id })
        assertTrue(expected.first().rolled)
        store.save(LocalAction(7, "[]", "+", posts.first().id, createdAt = 50))
        assertEquals(5, store.forRanking(active, 0).size)
        assertEquals(3, store.forRanking(active, 0, 50).size)
    }

    @Test
    fun chosenCuratorWorksWithoutAnyFollowsAndCanBeRemoved() {
        val s = db.store()
        val post = Event(child, parent, now() - 5, 1, emptyArray(), "A public note", "")
        s.cache(
            listOf(Cached("activity", "opaque", "", now(), 6, key, now(), """[["e","$child"]]"""))
        )
        val choice = trust(key, "Ana")
        s.save(choice)
        s.save(choice)
        assertTrue(s.follows().isEmpty())
        assertTrue(s.origins().isEmpty())
        fun build() = recommend(s, listOf(post), emptyList(), 1, testList = true)
        val card = build().single()
        assertEquals(key, card.curator)
        assertTrue(card.why.contains("Ana, a curator you chose, reposted"))
        s.replace(Issue(1, 2, 1, testList = true), listOf(card))
        assertEquals(key, s.slots().single().card.curator)
        val negative = less(child, Reason.Seen, "")
        s.put(negative)
        assertTrue(build().isEmpty())
        s.delete(negative)
        assertEquals(card.id, build().single().id)
        s.delete(choice)
        assertTrue(build().isEmpty())
    }

    @Test
    fun dislikesAreNotRecommendationsAndReactionUsesLastReference() {
        val s = db.store()
        fun row(content: String, id: String) =
            Cached(
                id,
                org.json.JSONObject().put("content", content).toString(),
                "",
                1,
                7,
                key,
                1,
                """[["e","thread"],["e","$id"]]""",
            )
        s.cache(listOf(row("-", "minus"), row("👎🏻", "down"), row("+", "yes")))
        assertEquals(mapOf("yes" to 1), s.curatorSignals(listOf(key), emptyMap(), 0)[key])
    }

    @Test
    fun onlyAnEndPageArchivesEachListOnceAndNeverAffectsHistory() {
        val store = db.store()
        val cards = listOf(Card(key, ""), Card(parent, ""))
        store.replace(Issue(5, 5, 25), cards)
        store.reach(5, 1)
        assertTrue(store.finished().isEmpty())
        store.reach(5, 2)
        store.reach(5, 0)
        store.reach(5, 2)
        assertEquals("$key,$parent", store.finished().single().ids)
        store.replace(Issue(5, 6, 25, testList = true), listOf(Card(child, "")))
        store.reach(5, 1)
        assertEquals(1, store.finished().size)
        store.reach(6, 1)
        assertEquals(listOf(true, false), store.finished().map { it.testList })
        assertEquals(setOf(key, parent), store.history().toSet())
        store.prune(6)
        assertEquals(6L, store.finished().single().built)
        store.replace(Issue(7, 7, 25), emptyList())
        store.reach(7, 0)
        assertEquals(1, store.finished().size)
        assertTrue(store.actions().isEmpty())
    }

    @Test
    fun buildRecoveryIsImmediateOnlyForDueSlots() {
        val due = now() - 60
        val future = now() + 3600
        for (priority in listOf(false, true)) {
            assertTrue("overdue" in scheduledWork(due, true, priority).tags)
            assertTrue(runCatching { scheduledWork(future, true, priority) }.isFailure)
        }
        assertTrue("scheduled" in scheduledWork(future, false, false).tags)
        assertTrue(runCatching { scheduledWork(future, false, true) }.isFailure)
    }

    @Test
    fun interruptionReportDistinguishesStoppedWorkFromEnrichment() {
        val report = BuildReport()
        report.buildType(false, true, 0, true)
        report.interrupted(
            stopLabel(androidx.work.WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY),
            false,
        )
        assertTrue(report.render().contains("Overdue recovery"))
        assertTrue(report.render().contains("List unchanged · Interrupted · Network constraint"))
        assertFalse(report.render().contains("List ready"))
        val finished = BuildReport()
        finished.interrupted(stopLabel(Int.MAX_VALUE), true)
        assertTrue(finished.render().contains("Enrichment interrupted · Reason unavailable"))
    }
}
