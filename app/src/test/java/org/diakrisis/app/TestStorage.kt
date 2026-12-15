package org.diakrisis.app

import androidx.room.Room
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
}
