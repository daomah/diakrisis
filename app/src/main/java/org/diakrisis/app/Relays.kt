package org.diakrisis.app

import android.content.Context
import android.util.Log
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.relay.client.NostrClient
import com.vitorpamplona.quartz.nip01Core.relay.client.listeners.RelayConnectionListener
import com.vitorpamplona.quartz.nip01Core.relay.client.reqs.fetchAsFlow
import com.vitorpamplona.quartz.nip01Core.relay.client.single.IRelayClient
import com.vitorpamplona.quartz.nip01Core.relay.commands.toClient.*
import com.vitorpamplona.quartz.nip01Core.relay.filters.Filter
import com.vitorpamplona.quartz.nip19Bech32.entities.NAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

const val defaults = "wss://relay.damus.io wss://relay.primal.net wss://nos.lol"
val pubkeyPattern = Regex("[0-9a-f]{64}")
val packKinds = listOf(39089, 30000)

fun Context.prefs() = getSharedPreferences("reader", Context.MODE_PRIVATE)

fun String.isRelay() = runCatching {
    val uri = URI(this)
    uri.scheme == "wss" && uri.host != null && uri.userInfo == null && uri.fragment == null
}
    .getOrDefault(false)

fun Context.starters() =
    assets.open("packs.txt").bufferedReader().useLines {
        it.mapNotNull { line -> NAddress.parse(line) }.filter { a -> a.kind in packKinds }.toList()
    }

fun List<Event>.latest() = sortedByDescending {
    it.createdAt
}
    .distinctBy {
        when (it.kind) {
            0,
            3,
            10002 -> "${it.kind}:${it.pubKey}"
            in 30000..39999 -> it.address
            else -> it.id
        }
    }

fun Event.members() = values("p").distinct().filter(pubkeyPattern::matches)

fun Store.read() = events().mapNotNull { Event.fromJsonOrNull(it.json) }.latest()

// One pool per operation, three parallel subscriptions, 24 total REQs at most.
class Relays(private val context: Context, private val store: Store) : AutoCloseable {
    companion object {
        private val connections = Semaphore(3)
    }

    private val blocked = ConcurrentHashMap.newKeySet<String>()
    private val fallback =
        context.prefs().getString("relays", defaults)!!.split(" ").filter { it.isRelay() }.take(3)
    private val client =
        NostrClient(transport()).apply {
            addConnectionListener(
                object : RelayConnectionListener {
                    override suspend fun onIncomingMessage(
                        relay: IRelayClient,
                        msgStr: String,
                        msg: Message,
                    ) {
                        if (msg is ClosedMessage && msg.message.startsWith("auth-required")) {
                            blocked.add(relay.url.url.trimEnd('/'))
                            Log.i("Diakrisis", "Skipping a relay that requires AUTH")
                        }
                    }
                }
            )
            connect()
        }
    private var budget = 24

    override fun close() = client.close()

    private suspend fun query(urls: List<String>, filters: List<Filter>): List<Event> =
        coroutineScope {
            if (filters.isEmpty()) return@coroutineScope emptyList()
            val selected =
                urls
                    .distinct()
                    .filter { it.isRelay() && it.trimEnd('/') !in blocked }
                    .take(minOf(3, budget))
            budget -= selected.size
            selected
                .map { url ->
                    async(Dispatchers.IO) {
                        var batch = emptyList<Event>()
                        try {
                            connections.withPermit {
                                withTimeoutOrNull(5500) {
                                    client.fetchAsFlow(url, filters).collect {
                                        batch = it.take(200)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                        }
                        val verified = batch.filter { e ->
                            e.content.length < 300000 &&
                                e.tags.size <= 5000 &&
                                e.createdAt <= now() + 300 &&
                                filters.any { it.match(e) } &&
                                e.valid()
                        }
                        store.cache(verified.map { Cached(it.id, it.toJson(), url, now()) })
                        verified
                    }
                }
                .awaitAll()
                .flatten()
                .latest()
        }

    private suspend fun outbox(authors: List<String>): List<String> {
        if (authors.isEmpty()) return fallback
        query(
            fallback,
            listOf(Filter(authors = authors, kinds = listOf(10002), limit = authors.size)),
        )
        val writes =
            store
                .read()
                .filter { it.kind == 10002 && it.pubKey in authors }
                .flatMap { e ->
                    e.tags
                        .filter { it.firstOrNull() == "r" && it.getOrNull(2) != "read" }
                        .mapNotNull { it.getOrNull(1) }
                }
                .filter { it.isRelay() }
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .map { it.key }
        return writes.take(2) + fallback
    }

    suspend fun discover(packsReady: suspend () -> Unit) {
        val seeds = context.starters()
        val urls = outbox(seeds.map { it.author })
        query(
            urls,
            seeds.map {
                Filter(
                    authors = listOf(it.author),
                    kinds = listOf(it.kind),
                    tags = mapOf("d" to listOf(it.dTag)),
                    limit = 1,
                )
            } + Filter(kinds = packKinds, limit = 40),
        )
        packsReady()
        val people =
            store
                .read()
                .filter { it.kind in packKinds }
                .sortedByDescending { e -> seeds.any { it.aTag() == e.address } }
                .take(12)
                .flatMap { listOf(it.pubKey) + it.members().take(8) }
                .distinct()
        profiles(people)
        val sample =
            store.read().filter { it.kind in packKinds }.take(5).flatMap { it.members().take(6) }
        if (sample.isNotEmpty())
            query(urls, listOf(Filter(authors = sample, kinds = listOf(1), limit = 8)))
    }

    suspend fun profiles(keys: List<String>) {
        if (keys.isNotEmpty())
            query(
                outbox(keys.take(100)),
                listOf(Filter(authors = keys.take(100), kinds = listOf(0), limit = 100)),
            )
    }

    suspend fun importSeed(identity: PublicIdentity): ImportSummary {
        val key = identity.key
        val urls = outbox(listOf(key))
        val filters = listOf(Filter(authors = listOf(key), kinds = listOf(3), limit = 1))
        val routes = (identity.relays.take(1) + urls + identity.relays).distinct()
        for (batch in routes.chunked(3)) {
            if (query(batch, filters).isNotEmpty()) break
        }
        val list =
            store.read().firstOrNull { it.kind == 3 && it.pubKey == key }
                ?: throw ImportProblem(
                    "Public key found, but no verified follow list was available. Retry or check fallback relays in Settings."
                )
        return store.applySeed(list)
    }

    suspend fun conversation(ids: List<String>): List<Event> {
        val targets = ids.filter(pubkeyPattern::matches).distinct().take(2)
        if (targets.isEmpty()) return emptyList()
        return query(
            fallback,
            listOf(Filter(ids = targets, kinds = listOf(1, 30023), limit = targets.size)),
        )
    }

    // Resolve an entire batch independently of paging, saves and other private actions.
    suspend fun enrich(cards: List<Card>) {
        val ids = cards.map { it.id }.toSet()
        val cached =
            store.events().mapNotNull { Event.fromJsonOrNull(it.json) }.associateBy { it.id }
        val notes = ids.mapNotNull { cached[it] }
        val refs = notes.flatMap { references(it.content) }
        val quotes = refs.filterNot { it.profile }.map { it.hex }.distinct().take(40)
        val missing = quotes.filterNot { it in cached }
        val resolved =
            if (missing.isEmpty()) emptyList()
            else
                query(
                    fallback,
                    listOf(Filter(ids = missing, kinds = listOf(1, 30023), limit = missing.size)),
                )
        val all = notes + quotes.mapNotNull { cached[it] } + resolved
        val known = cached.values.filter { it.kind == 0 }.map { it.pubKey }.toSet()
        val people =
            (all.map { it.pubKey } +
                    all.flatMap { references(it.content) }.filter { it.profile }.map { it.hex })
                .distinct()
                .filterNot { it in known }
                .take(100)
        if (people.isNotEmpty())
            query(
                fallback,
                listOf(Filter(authors = people, kinds = listOf(0), limit = people.size)),
            )
    }

    suspend fun fetch(people: List<String>, first: Boolean) {
        if (people.isEmpty()) return
        val authors = people.take(100)
        val urls = outbox(authors)
        query(
            urls,
            listOf(
                Filter(authors = authors, kinds = listOf(3), limit = 60),
                Filter(authors = authors, kinds = listOf(1), limit = 90),
                Filter(authors = authors, kinds = listOf(30023), limit = 30),
            ),
        )
        // Direct follows are enough for a cold start.
        if (first && store.actions().none { it.kind in weights }) return
        val second = store.read().secondDegree(authors)
        val curators = authors + second
        val activity =
            query(
                if (second.isEmpty()) urls else outbox(second),
                listOf(Filter(authors = curators, kinds = weights.keys.toList(), limit = 150)),
            )
        // Resolve public references independently of the reader's private scores.
        val ids =
            activity.flatMap { it.values("e") }.filter(pubkeyPattern::matches).distinct().take(80)
        val articles =
            activity
                .flatMap { it.values("a") }
                .filter { it.startsWith("30023:") }
                .map { it.split(":", limit = 3) }
                .filter { it.size == 3 && pubkeyPattern.matches(it[1]) }
                .take(10)
        val filters = articles.map {
            Filter(
                authors = listOf(it[1]),
                kinds = listOf(30023),
                tags = mapOf("d" to listOf(it[2])),
            )
        }
        query(
            urls,
            filters +
                if (ids.isEmpty()) emptyList()
                else listOf(Filter(ids = ids, kinds = listOf(1, 30023), limit = 80)),
        )
    }
}
