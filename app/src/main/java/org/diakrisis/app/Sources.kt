package org.diakrisis.app

import android.content.Context
import androidx.room.*
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.NAddress
import com.vitorpamplona.quartz.nip19Bech32.entities.NPub

@Entity(
    primaryKeys = ["member", "owner", "label"],
    foreignKeys =
        [
            ForeignKey(
                entity = Follow::class,
                parentColumns = ["pubkey"],
                childColumns = ["member"],
                onDelete = ForeignKey.CASCADE,
            )
        ],
)
data class Origin(val member: String, val owner: String, val label: String)

data class Source(
    val title: String,
    val owner: String? = null,
    val possible: Boolean = false,
    val id: String = owner ?: title,
)

data class Sources(val members: Map<Source, Set<String>> = emptyMap()) {
    fun enabled(disabled: Set<String>) =
        Sources(members.filterKeys { !it.possible && it.id !in disabled })

    val keys
        get() = members.values.flatten().toSet()

    fun forAuthor(key: String) = members.filterValues { key in it }.keys

    fun describe(key: String) = forAuthor(key).joinToString(" · ") { it.title }
}

fun Store.sources(c: Context, rows: List<Follow>, packs: List<Event>): Sources {
    val groups = linkedMapOf<Source, MutableSet<String>>()
    fun add(source: Source, key: String) {
        groups.getOrPut(source) { linkedSetOf() }.add(key)
    }
    val imports = origins()
    val tracked = imports.mapTo(hashSetOf()) { it.member }
    for ((owner, entries) in imports.groupBy { it.owner }) {
        val npub = NPub.create(owner)
        val labels = entries.map { it.label }.filter { it.isNotBlank() }.distinct()
        val title = (labels + (npub.take(11) + "…" + npub.takeLast(6))).joinToString(" · ")
        groups[Source(title, npub)] = entries.mapTo(linkedSetOf()) { it.member }
    }
    val packNames = packs.associate {
        "pack:" + NAddress.createOrNull(it.kind, it.pubKey, it.tag("d"), null) to it.title
    }
    val legacy = hashSetOf<String>()
    for ((key, source) in rows) {
        when {
            source == "import:kind3" ->
                if (key !in tracked) {
                    legacy.add(key)
                    add(Source("Earlier import · source unknown", id = "legacy"), key)
                }
            source.startsWith("pack:") ->
                add(
                    Source(
                        "Pack · " + (packNames[source]?.ifBlank { null } ?: source.takeLast(12)),
                        id = source,
                    ),
                    key,
                )
            else -> add(Source("Followed individually", id = "manual"), key)
        }
    }
    // A cached lookup is evidence of membership only, never proof of an import.
    if (legacy.isNotEmpty()) {
        // Old npub and Amber imports had no identity log. Only suggest a match if a
        // verified list arrived just before the entire batch of unknown follows.
        val batches =
            rows
                .filter { it.pubkey in legacy }
                .groupBy { it.addedAt }
                .filterValues { it.size >= 2 }
                .entries
                .sortedByDescending { it.key }
                .take(24)
        val times = batches.flatMap { (time, _) -> (time - 10..time).toList() }.distinct()
        val lookups =
            c.prefs().all.filter { (k, v) ->
                '@' in k && ':' !in k && v is String && pubkeyPattern.matches(v)
            }
        val lists =
            authored(listOf(3), lookups.values.filterIsInstance<String>()).associateBy { it.pubKey }
        for ((label, key) in lookups) {
            val list = lists[key as String] ?: continue
            val source = Source("Cached match · $label", NPub.create(key), true)
            list.members().filter { it in legacy }.forEach { add(source, it) }
        }
        if (times.isNotEmpty())
            for (cached in nearbyLists(times)) {
                if (cached.pubkey in lists) continue
                val list = Event.fromJsonOrNull(cached.json) ?: continue
                val keys = list.members().toHashSet()
                val npub = NPub.create(list.pubKey)
                val source =
                    Source("Cached match · " + npub.take(11) + "…" + npub.takeLast(6), npub, true)
                for ((time, batch) in batches) {
                    if (time - cached.fetched in 0L..10L && batch.all { it.pubkey in keys }) {
                        batch.forEach { add(source, it.pubkey) }
                    }
                }
            }
    }
    return Sources(groups)
}
