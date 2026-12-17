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

data class CachedAuthor(val id: String, val pubkey: String)

@Entity(indices = [Index("kind", "pubkey"), Index("createdAt"), Index("fetched")])
data class Cached(
    @PrimaryKey val id: String,
    val json: String,
    val relay: String,
    val fetched: Long,
    @ColumnInfo(defaultValue = "-1") val kind: Int,
    @ColumnInfo(defaultValue = "''") val pubkey: String,
    @ColumnInfo(defaultValue = "0") val createdAt: Long,
    @ColumnInfo(defaultValue = "'[]'") val tags: String,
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
    @ColumnInfo(defaultValue = "0") val completed: Boolean = false,
    val quoteStart: Int? = null,
    val quoteEnd: Int? = null,
)

@Entity
data class Follow(@PrimaryKey val pubkey: String, val source: String, val addedAt: Long = now())

@Entity
data class Issue(
    @PrimaryKey val scheduled: Long,
    val built: Long,
    val size: Int,
    val position: Int = 0,
    @ColumnInfo(defaultValue = "0") val testList: Boolean = false,
)

@Entity
data class FinishedList(
    @PrimaryKey val built: Long,
    val scheduled: Long,
    val testList: Boolean,
    val ids: String,
)

@Entity data class Presented(@PrimaryKey val id: String, val shownAt: Long)

@Entity
data class BookmarkSet(
    @PrimaryKey val identifier: String,
    val title: String,
    val tags: String,
    val createdAt: Long,
)

@Entity data class Slot(@PrimaryKey val position: Int, @Embedded val card: Card)

fun template(
    event: Event,
    kind: Int,
    text: String,
    edition: Long,
    list: String = "Later",
    relay: String = "",
): LocalAction {
    val address = event.address.takeIf { event.kind == 30023 }
    val ref = if (address == null) listOf("e", event.id) else listOf("a", address)
    val author = listOf("p", event.pubKey)
    val eventRef = if (relay.isBlank()) listOf("e", event.id) else listOf("e", event.id, relay)
    val tags =
        when (kind) {
            9802 -> listOf(ref, author)
            30003 -> listOf(listOf("d", UUID.randomUUID().toString()), listOf("title", list), ref)
            7 ->
                listOfNotNull(
                    eventRef,
                    author,
                    listOf("k", event.kind.toString()),
                    address?.let { listOf("a", it) },
                )
            16 -> listOf(listOf("k", event.kind.toString()), ref, eventRef, author)
            else -> listOf(eventRef, author)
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

    @Query("SELECT * FROM Cached WHERE kind IN (:kinds)")
    abstract fun kinds(kinds: List<Int>): List<Cached>

    @Query(
        "SELECT * FROM Cached WHERE kind IN (:kinds) AND pubkey IN (:authors) ORDER BY createdAt DESC"
    )
    abstract fun forAuthors(kinds: List<Int>, authors: List<String>): List<Cached>

    @Query("SELECT * FROM Cached WHERE id IN (:ids)")
    abstract fun byIds(ids: List<String>): List<Cached>

    @Query(
        "SELECT id,pubkey FROM Cached WHERE kind IN (1,30023) ORDER BY createdAt DESC LIMIT :count"
    )
    abstract fun recentIndex(count: Int): List<CachedAuthor>

    @Query("SELECT * FROM Cached WHERE kind IN (1,30023) ORDER BY createdAt DESC LIMIT :count")
    abstract fun recent(count: Int): List<Cached>

    @Query(
        "SELECT * FROM Cached WHERE id IN (SELECT id FROM Slot UNION SELECT target FROM LocalAction)"
    )
    abstract fun kept(): List<Cached>

    @Query("SELECT * FROM LocalAction ORDER BY createdAt DESC,rowid DESC")
    abstract fun watchActions(): kotlinx.coroutines.flow.Flow<List<LocalAction>>

    @Query("SELECT pubkey FROM Follow")
    abstract fun watchFollows(): kotlinx.coroutines.flow.Flow<List<String>>

    @Query("SELECT id FROM Slot ORDER BY position")
    abstract fun watchCards(): kotlinx.coroutines.flow.Flow<List<String>>

    @Query(
        "DELETE FROM Cached WHERE fetched < :cutoff AND id NOT IN (SELECT target FROM LocalAction) AND id NOT IN (SELECT id FROM Slot)"
    )
    abstract fun pruneCache(cutoff: Long)

    @Query("DELETE FROM Presented WHERE shownAt<:cutoff AND id NOT IN (SELECT id FROM Slot)")
    abstract fun pruneHistory(cutoff: Long)

    @Transaction
    open fun prune(cutoff: Long) {
        pruneCache(cutoff)
        pruneHistory(cutoff)
        pruneFinished(cutoff)
    }

    @Query("SELECT id FROM Presented") abstract fun history(): List<String>

    @Upsert abstract fun record(rows: List<Presented>)

    @Query("SELECT relay FROM Cached WHERE id=:id") abstract fun hint(id: String): String?

    @Query("SELECT * FROM LocalAction ORDER BY createdAt DESC, rowid DESC")
    abstract fun actions(): List<LocalAction>

    @Upsert abstract fun put(action: LocalAction)

    @Delete abstract fun erase(action: LocalAction)

    @Query("SELECT * FROM LocalAction WHERE kind=30003") abstract fun bookmarks(): List<LocalAction>

    @Query("SELECT * FROM BookmarkSet") abstract fun sets(): List<BookmarkSet>

    @Upsert abstract fun putSet(row: BookmarkSet)

    @Query("DELETE FROM BookmarkSet WHERE identifier=:id") abstract fun dropSet(id: String)

    @Transaction
    open fun save(action: LocalAction) {
        if (action.kind != 30003) {
            put(action)
            return
        }
        val rows = bookmarks()
        val old = rows.find { it.localId == action.localId }
        val name = action.listName()
        val id =
            sets().find { it.title == name }?.identifier
                ?: if (old == null) action.listId() else UUID.randomUUID().toString()
        val tags = JSONArray(action.tags)
        tags.getJSONArray(0).put(1, id)
        put(action.copy(tags = tags.toString()))
        if (old != null && old.listId() != id) rebuild(old.listId())
        if (old == null || old.listId() != id) rebuild(id)
    }

    @Transaction
    open fun delete(action: LocalAction) {
        erase(action)
        if (action.kind == 30003) rebuild(action.listId())
    }

    open fun rebuild(id: String) {
        val members = bookmarks().filter { it.listId() == id }
        if (members.isEmpty()) dropSet(id) else putSet(bookmarkSet(members, now()))
    }

    @Transaction
    open fun renameList(id: String, title: String) {
        require(
            title.isNotBlank() &&
                title != "Later" &&
                sets().none { it.title == title && it.identifier != id }
        )
        val members = bookmarks().filter { it.listId() == id }
        require(members.isNotEmpty() && members.first().listName() != "Later")
        members.forEach { put(it.named(title)) }
        rebuild(id)
    }

    @Query("SELECT * FROM Follow") abstract fun follows(): List<Follow>

    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun insert(rows: List<Follow>)

    @Query(
        "SELECT * FROM Cached WHERE kind=3 AND fetched IN (:times) ORDER BY fetched DESC LIMIT 16"
    )
    abstract fun nearbyLists(times: List<Long>): List<Cached>

    @Query("UPDATE Cached SET fetched=:time WHERE id IN (:ids)")
    abstract fun confirm(ids: List<String>, time: Long)

    @Query(
        "SELECT DISTINCT pubkey FROM Cached WHERE kind=:kind AND pubkey IN (:authors) AND fetched>=:since"
    )
    abstract fun recentAuthors(kind: Int, authors: List<String>, since: Long): List<String>

    @Query(
        "SELECT pubkey,kind,tags,CASE WHEN kind=7 THEN json END AS reactionJson FROM Cached WHERE kind IN (:kinds) AND pubkey IN (:authors) AND createdAt>=:since ORDER BY createdAt DESC,id LIMIT 1500"
    )
    abstract fun activity(kinds: List<Int>, authors: List<String>, since: Long): List<ActivityTags>

    @Query("SELECT * FROM Origin") abstract fun origins(): List<Origin>

    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun rememberOrigins(rows: List<Origin>)

    @Transaction
    open fun applySeed(event: Event, label: String = ""): ImportSummary {
        require(event.kind == 3)
        val keys = event.members()
        val known = follows().map { it.pubkey }.toSet()
        val additions = keys.filterNot { it in known }
        insert(additions.map { Follow(it, "import:kind3") })
        rememberOrigins(keys.map { Origin(it, event.pubKey, label) })
        return ImportSummary(keys.size, additions.size)
    }

    @Query(
        "DELETE FROM Follow WHERE source='import:kind3' AND pubkey IN (SELECT member FROM Origin WHERE owner=:owner) AND NOT EXISTS (SELECT 1 FROM Origin WHERE member=Follow.pubkey AND owner!=:owner)"
    )
    abstract fun removeExclusive(owner: String): Int

    @Query("DELETE FROM Origin WHERE owner=:owner") abstract fun detach(owner: String)

    @Transaction
    open fun removeSeed(owner: String): Int {
        val count = removeExclusive(owner)
        detach(owner)
        return count
    }

    @Transaction
    open fun refreshSeed(event: Event): ImportSummary {
        val prior = origins().filter { it.owner == event.pubKey }
        require(event.kind == 3 && prior.isNotEmpty())
        val keys = event.members().toSet()
        val obsolete = prior.map { it.member }.toSet() - keys
        val labels = prior.map { it.label }.distinct()
        val added = applySeed(event, labels.first())
        for (label in labels.drop(1)) rememberOrigins(keys.map { Origin(it, event.pubKey, label) })
        if (obsolete.isNotEmpty()) {
            obsolete.chunked(800).forEach { detachMembers(event.pubKey, it) }
            obsolete.chunked(800).forEach { removeOrphans(it) }
        }
        return added
    }

    @Query("DELETE FROM Origin WHERE owner=:owner AND member IN (:keys)")
    abstract fun detachMembers(owner: String, keys: List<String>)

    @Query(
        "DELETE FROM Follow WHERE source='import:kind3' AND pubkey IN (:keys) AND pubkey NOT IN (SELECT member FROM Origin)"
    )
    abstract fun removeOrphans(keys: List<String>)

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

    @Query("UPDATE Issue SET position=:page WHERE built=:built")
    abstract fun move(built: Long, page: Int): Int

    @Query("UPDATE Slot SET seen=1 WHERE position=:page") abstract fun mark(page: Int)

    @Query("SELECT * FROM FinishedList ORDER BY built DESC")
    abstract fun finished(): List<FinishedList>

    @Query(
        "DELETE FROM FinishedList WHERE built<:cutoff AND built NOT IN (SELECT built FROM Issue)"
    )
    abstract fun pruneFinished(cutoff: Long)

    @Query("SELECT COUNT(*) FROM Slot") abstract fun cardCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract fun finish(list: FinishedList)

    @Transaction
    open fun reach(built: Long, page: Int) {
        if (move(built, page) == 0) return
        mark(page)
        if (page > 0 && page == cardCount()) {
            val issue = requireNotNull(current())
            finish(
                FinishedList(
                    issue.built,
                    issue.scheduled,
                    issue.testList,
                    slots().joinToString(",") { it.card.id },
                )
            )
        }
    }

    @Transaction
    open fun replace(issue: Issue, cards: List<Card>) {
        if (!issue.testList) record(cards.map { Presented(it.id, issue.built) })
        clearCards()
        clearIssue()
        setIssue(issue)
        setSlots(cards.mapIndexed(::Slot))
    }
}

@Database(
    entities =
        [
            Cached::class,
            LocalAction::class,
            Follow::class,
            Origin::class,
            Issue::class,
            Slot::class,
            Presented::class,
            FinishedList::class,
            BookmarkSet::class,
        ],
    version = 7,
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
                            .addMigrations(
                                upgrade1,
                                upgrade2,
                                upgrade3,
                                upgrade4,
                                upgrade5,
                                upgrade6,
                            )
                            .build()
                            .also { db = it }
                }
    }
}
