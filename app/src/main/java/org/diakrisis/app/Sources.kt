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

data class Source(val title: String, val owner: String? = null, val possible: Boolean = false)

data class Sources(val members: Map<Source, Set<String>> = emptyMap()) {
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
                    add(Source("Earlier import · source unknown"), key)
                }
            source.startsWith("pack:") ->
                add(
                    Source(
                        "Pack · " + (packNames[source]?.ifBlank { null } ?: source.takeLast(12))
                    ),
                    key,
                )
            else -> add(Source("Followed individually"), key)
        }
    }
    // A cached lookup is evidence of membership only, never proof of an import.
    if (legacy.isNotEmpty()) {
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
    }
    return Sources(groups)
}
