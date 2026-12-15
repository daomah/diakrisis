package org.diakrisis.app

import android.content.Context
import androidx.room.*
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import java.util.UUID
import org.json.JSONArray

fun now() = System.currentTimeMillis() / 1000

fun Event.values(key: String) = tags.mapNotNull {
    if (it.firstOrNull() == key) it.getOrNull(1) else null
}

fun Event.tag(key: String) = values(key).firstOrNull().orEmpty()

val Event.address
    get() = "$kind:$pubKey:${tag("d")}"
val Event.title
    get() = tag("title").ifBlank { tag("name").ifBlank { tag("d") } }

fun Event.valid() = runCatching {
    verify()
}
    .getOrDefault(false)

@Entity
data class Cached(
    @PrimaryKey val id: String,
    val json: String,
    val relay: String,
    val fetched: Long,
)

@Entity
data class LocalAction(
    val kind: Int,
    val tags: String,
    val content: String,
    val target: String,
    val address: String? = null,
    val source: String = "manual",
    val createdAt: Long = now(),
    @PrimaryKey val localId: String = UUID.randomUUID().toString(),
    val visibility: String = "private",
    val publishedEventId: String? = null,
    val editionId: Long = 0,
)

@Entity
data class Follow(@PrimaryKey val pubkey: String, val source: String, val addedAt: Long = now())

@Entity
data class Issue(
    @PrimaryKey val scheduled: Long,
    val built: Long,
    val size: Int,
    val position: Int = 0,
)

@Entity data class Slot(@PrimaryKey val position: Int, @Embedded val card: Card)

fun template(
    event: Event,
    kind: Int,
    text: String,
    edition: Long,
    list: String = "Later",
): LocalAction {
    val address = event.address.takeIf { event.kind == 30023 }
    val ref = if (address == null) listOf("e", event.id) else listOf("a", address)
    val author = listOf("p", event.pubKey)
    val tags =
        when (kind) {
            9802 -> listOf(ref, author)
            30003 -> listOf(listOf("d", list), ref)
            16 -> listOf(listOf("k", event.kind.toString()), ref, listOf("e", event.id), author)
            else -> listOf(listOf("e", event.id), author)
        }
    return LocalAction(
        kind,
        JSONArray(tags).toString(),
        if (kind == 6 || kind == 16) event.toJson() else text,
        event.id,
        address,
        editionId = edition,
    )
}

@Dao
abstract class Store {
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract fun cache(rows: List<Cached>)

    @Query("SELECT * FROM Cached") abstract fun events(): List<Cached>

    @Query(
        "DELETE FROM Cached WHERE fetched < :cutoff AND id NOT IN (SELECT target FROM LocalAction) AND id NOT IN (SELECT id FROM Slot)"
    )
    abstract fun prune(cutoff: Long)

    @Query("SELECT * FROM LocalAction ORDER BY createdAt DESC, rowid DESC")
    abstract fun actions(): List<LocalAction>

    @Upsert abstract fun save(action: LocalAction)

    @Delete abstract fun delete(action: LocalAction)

    @Query("SELECT * FROM Follow") abstract fun follows(): List<Follow>

    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insert(rows: List<Follow>)

    @Query("DELETE FROM Follow WHERE pubkey=:key") abstract fun unfollow(key: String)

    @Transaction
    open fun change(keys: List<String>, source: String, remove: Boolean = false) {
        val before = follows().map { it.pubkey }.toMutableSet()
        val changed = keys.distinct().filter { if (remove) before.remove(it) else before.add(it) }
        if (changed.isEmpty()) return
        if (remove) changed.forEach(::unfollow) else insert(changed.map { Follow(it, source) })
        val tags =
            JSONArray(
                listOf(listOf("d", "private-follows")) + before.sorted().map { listOf("p", it) }
            )
        save(
            LocalAction(
                30000,
                tags.toString(),
                "",
                changed.joinToString(","),
                source = (if (remove) "remove:" else "add:") + source,
            )
        )
    }

    @Query("SELECT * FROM Issue LIMIT 1") abstract fun current(): Issue?

    @Query("SELECT * FROM Slot ORDER BY position") abstract fun slots(): List<Slot>

    @Query("DELETE FROM Slot") abstract fun clearCards()

    @Query("DELETE FROM Issue") abstract fun clearIssue()

    @Insert abstract fun setIssue(issue: Issue)

    @Insert abstract fun setSlots(slots: List<Slot>)

    @Query("UPDATE Issue SET position=:page WHERE scheduled=:scheduled")
    abstract fun move(scheduled: Long, page: Int): Int

    @Query("UPDATE Slot SET seen=1 WHERE position=:page") abstract fun mark(page: Int)

    @Transaction
    open fun reach(scheduled: Long, page: Int) {
        if (move(scheduled, page) > 0) mark(page)
    }

    @Transaction
    open fun replace(issue: Issue, cards: List<Card>) {
        clearCards()
        clearIssue()
        setIssue(issue)
        setSlots(cards.mapIndexed(::Slot))
    }
}

@Database(
    entities = [Cached::class, LocalAction::class, Follow::class, Issue::class, Slot::class],
    version = 1,
)
abstract class Library : RoomDatabase() {
    abstract fun store(): Store

    companion object {
        @Volatile private var db: Library? = null

        fun open(context: Context): Library =
            db
                ?: synchronized(this) {
                    db
                        ?: Room.databaseBuilder(
                                context.applicationContext,
                                Library::class.java,
                                "diakrisis",
                            )
                            .build()
                            .also { db = it }
                }
    }
}
