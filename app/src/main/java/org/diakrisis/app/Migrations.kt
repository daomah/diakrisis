package org.diakrisis.app

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID
import org.json.JSONArray

fun LocalAction.listId() = JSONArray(tags).getJSONArray(0).getString(1)

fun LocalAction.listName() =
    JSONArray(tags).getJSONArray(1).let {
        if (it.getString(0) == "title") it.getString(1) else listId()
    }

fun LocalAction.named(title: String): LocalAction {
    val data = JSONArray(tags)
    data.getJSONArray(1).put(1, title)
    return copy(tags = data.toString())
}

// Individual memberships retain their action times. Only the complete set is replaceable.
fun bookmarkSet(rows: List<LocalAction>, time: Long): BookmarkSet {
    val first = rows.first()
    val tags =
        JSONArray()
            .put(JSONArray(listOf("d", first.listId())))
            .put(JSONArray(listOf("title", first.listName())))
    rows
        .distinctBy { it.address ?: it.target }
        .forEach { tags.put(JSONArray(it.tags).getJSONArray(2)) }
    return BookmarkSet(first.listId(), first.listName(), tags.toString(), time)
}

val upgrade1 =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE LocalAction ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE LocalAction ADD COLUMN quoteStart INTEGER")
            db.execSQL("ALTER TABLE LocalAction ADD COLUMN quoteEnd INTEGER")
            db.execSQL(
                "CREATE TABLE Presented(id TEXT NOT NULL PRIMARY KEY,shownAt INTEGER NOT NULL)"
            )
            db.execSQL("INSERT OR IGNORE INTO Presented SELECT id,built FROM Slot CROSS JOIN Issue")
            db.execSQL(
                "CREATE TABLE BookmarkSet(identifier TEXT NOT NULL PRIMARY KEY,title TEXT NOT NULL,tags TEXT NOT NULL,createdAt INTEGER NOT NULL)"
            )
            val groups = mutableMapOf<String, MutableList<LocalAction>>()
            db.query(
                    "SELECT localId,tags,target,address,createdAt FROM LocalAction WHERE kind=30003 ORDER BY createdAt,localId"
                )
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        val old = JSONArray(cursor.getString(1))
                        val title = old.getJSONArray(0).getString(1)
                        val rows = groups.getOrPut(title) { mutableListOf() }
                        val id = rows.firstOrNull()?.listId() ?: UUID.randomUUID().toString()
                        val tags =
                            JSONArray()
                                .put(JSONArray(listOf("d", id)))
                                .put(JSONArray(listOf("title", title)))
                                .put(old.getJSONArray(1))
                        rows.add(
                            LocalAction(
                                30003,
                                tags.toString(),
                                "",
                                cursor.getString(2),
                                cursor.getString(3),
                                createdAt = cursor.getLong(4),
                                localId = cursor.getString(0),
                            )
                        )
                    }
                }
            groups.values.forEach { rows ->
                rows.forEach {
                    db.execSQL(
                        "UPDATE LocalAction SET tags=? WHERE localId=?",
                        arrayOf(it.tags, it.localId),
                    )
                }
                val set = bookmarkSet(rows, rows.last().createdAt)
                db.execSQL(
                    "INSERT INTO BookmarkSet VALUES(?,?,?,?)",
                    arrayOf<Any>(set.identifier, set.title, set.tags, set.createdAt),
                )
            }
            db.query(
                    "SELECT a.localId,a.tags,a.address,a.kind,c.relay FROM LocalAction a LEFT JOIN Cached c ON a.target=c.id WHERE a.kind IN (6,7,16)"
                )
                .use { cur ->
                    val changes = mutableMapOf<String, String>()
                    while (cur.moveToNext()) {
                        val tags = JSONArray(cur.getString(1))
                        val address = cur.getString(2)
                        val relay = cur.getString(4)
                        for (i in 0 until tags.length()) {
                            val tag = tags.getJSONArray(i)
                            if (
                                tag.optString(0) == "e" &&
                                    tag.length() == 2 &&
                                    !relay.isNullOrBlank()
                            )
                                tag.put(relay)
                        }
                        if (cur.getInt(3) == 7) {
                            tags.put(JSONArray(listOf("k", address?.substringBefore(":") ?: "1")))
                            if (address != null) tags.put(JSONArray(listOf("a", address)))
                        }
                        changes[cur.getString(0)] = tags.toString()
                    }
                    changes.forEach { (id, tags) ->
                        db.execSQL(
                            "UPDATE LocalAction SET tags=? WHERE localId=?",
                            arrayOf(tags, id),
                        )
                    }
                }
        }
    }

val upgrade2 =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Cached ADD COLUMN kind INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE Cached ADD COLUMN pubkey TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE Cached ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE Cached ADD COLUMN tags TEXT NOT NULL DEFAULT '[]'")
            var after = ""
            do {
                val rows = mutableListOf<Pair<String, String>>()
                db.query(
                        "SELECT id,json FROM Cached WHERE id>? ORDER BY id LIMIT 32",
                        arrayOf(after),
                    )
                    .use { cursor ->
                        while (cursor.moveToNext()) rows +=
                            cursor.getString(0) to cursor.getString(1)
                    }
                for ((id, json) in rows) {
                    after = id
                    val e = runCatching { org.json.JSONObject(json) }.getOrNull() ?: continue
                    db.execSQL(
                        "UPDATE Cached SET kind=?,pubkey=?,createdAt=?,tags=? WHERE id=?",
                        arrayOf<Any>(
                            e.optInt("kind", -1),
                            e.optString("pubkey"),
                            e.optLong("created_at"),
                            e.optJSONArray("tags")?.toString() ?: "[]",
                            id,
                        ),
                    )
                }
            } while (rows.isNotEmpty())
            db.execSQL("CREATE INDEX index_Cached_kind_pubkey ON Cached(kind,pubkey)")
            db.execSQL("CREATE INDEX index_Cached_createdAt ON Cached(createdAt)")
        }
    }

val upgrade3 =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS Origin (member TEXT NOT NULL, owner TEXT NOT NULL, label TEXT NOT NULL, PRIMARY KEY(member,owner,label), FOREIGN KEY(member) REFERENCES Follow(pubkey) ON DELETE CASCADE)"
            )
        }
    }

val upgrade4 =
    object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Issue ADD COLUMN testList INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX index_Cached_fetched ON Cached(fetched)")
        }
    }

val upgrade5 =
    object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Slot ADD COLUMN curator TEXT")
        }
    }

val upgrade6 =
    object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE FinishedList(built INTEGER NOT NULL PRIMARY KEY, scheduled INTEGER NOT NULL, testList INTEGER NOT NULL, ids TEXT NOT NULL)"
            )
            // Only the current list still has an ordered set of cards and a saved page.
            db.execSQL(
                """INSERT INTO FinishedList SELECT built,scheduled,testList,
            (SELECT group_concat(id, ',') FROM (SELECT id FROM Slot ORDER BY position))
            FROM Issue WHERE position>0 AND position=(SELECT count(*) FROM Slot)"""
            )
        }
    }
