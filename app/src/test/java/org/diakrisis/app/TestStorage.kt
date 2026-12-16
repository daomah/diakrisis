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
}
