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

fun List<Cached>.decode() = mapNotNull { Event.fromJsonOrNull(it.json) }

fun Store.packs() = kinds(packKinds).decode().latest()

fun Store.authored(kinds: List<Int>, keys: List<String>) =
    keys.distinct().chunked(800).flatMap { forAuthors(kinds, it).decode() }.latest()

fun Store.related(ids: List<String>) = ids.distinct().chunked(800).flatMap { byIds(it).decode() }

fun Store.forRanking(authors: List<String>, offset: Int, resetAt: Long = 0): List<Event> {
    val batch = authorBatches(authors, offset).flatten()
    val trusted = actions().trusted()
    if (trusted.isEmpty() && actions().none { it.kind in weights && it.createdAt > resetAt }) {
        // With no taste signals, only active authors can supply fresh cards. Keep
        // the same recency window and all held cards for rollover and references.
        val active = authors.toHashSet()
        val ids = recentIndex(3000).filter { it.pubkey in active }.map { it.id }
        val indexed = related(ids).associateBy { it.id }
        return (authored(listOf(10002), batch) + kept().decode() + ids.mapNotNull(indexed::get))
            .latest()
    }
    val graph = authored(listOf(3), batch)
    val directory = authored(listOf(10002), batch + graph.secondDegree(batch) + trusted)
    return (directory + graph + kept().decode() + recent(3000).decode()).latest()
}

// Fit three batches of three 80-author filters per kind into bounded REQs.
// Advance the starting point even when a full follow list fits, to vary relay coverage.
fun authorBatches(people: List<String>, offset: Int): List<List<String>> {
    if (people.isEmpty()) return emptyList()
    val start = offset.mod(people.size)
    return List(minOf(720, people.size)) { people[(start + it) % people.size] }.chunked(240)
}

fun postFilters(batch: List<String>) = postFilters(batch, true)

fun postFilters(batch: List<String>, includeGraph: Boolean): List<Filter> {
    val groups = batch.chunked(80)
    return groups.flatMap { keys ->
        listOfNotNull(
            Filter(authors = keys, kinds = listOf(1), limit = 90 / groups.size),
            Filter(authors = keys, kinds = listOf(30023), limit = 30 / groups.size),
            if (includeGraph) Filter(authors = keys, kinds = listOf(3), limit = 60 / groups.size)
            else null,
        )
    }
}

fun seedFilters(key: String) =
    listOf(3, 10002).map { Filter(authors = listOf(key), kinds = listOf(it), limit = 1) }

// One pool per operation, three parallel subscriptions, 24 total REQs at most.
class Relays(
    private val context: Context,
    private val store: Store,
    initial: List<Event>? = null,
    private val report: BuildReport? = null,
) : AutoCloseable {
    // Only a reading-list build reuses a snapshot. Other operations see live Room updates.
    private val snapshot = initial?.let { events ->
        ConcurrentHashMap(events.associateBy { it.id })
    }

    fun buildEvents() =
        snapshot?.values?.toList()?.latest() ?: store.kinds(listOf(10002)).decode().latest()

    companion object {
        private val connections = Semaphore(5)
        private val blocked = ConcurrentHashMap.newKeySet<String>()
        private var leases = 0
        private val shared by lazy {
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
            }
        }

        @Synchronized
        private fun acquire(): NostrClient {
            if (leases == 0) {
                blocked.clear()
                shared.connect()
            }
            leases++
            return shared
        }

        @Synchronized
        private fun release() {
            if (--leases == 0) shared.disconnect()
        }
    }

    private val fallback =
        context.prefs().getString("relays", defaults)!!.split(" ").filter { it.isRelay() }.take(3)
    private val client = acquire()
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    private var budget = 24
    private var relayWaitMs = 5500L

    override fun close() {
        if (closed.compareAndSet(false, true)) release()
    }

    private suspend fun query(
        urls: List<String>,
        filters: List<Filter>,
        phase: Phase = Phase.Other,
    ): List<Event> =
        request(urls.distinct().filter { available(it) }.take(3).map { it to filters }, phase)

    private fun available(url: String) = url.isRelay() && url.trimEnd('/') !in blocked

    private suspend fun request(
        requests: List<Pair<String, List<Filter>>>,
        phase: Phase = Phase.Other,
    ): List<Event> = coroutineScope {
        val selected =
            synchronized(this@Relays) {
                requests
                    .filter { it.second.isNotEmpty() && available(it.first) }
                    .take(budget)
                    .also { budget -= it.size }
            }
        selected
            .map { (url, filters) ->
                async(Dispatchers.IO) {
                    var batch = emptyList<Event>()
                    val began = android.os.SystemClock.elapsedRealtime()
                    var status = Outcome.Cancelled
                    try {
                        connections.withPermit {
                            val finished =
                                withTimeoutOrNull(relayWaitMs) {
                                    client.fetchAsFlow(url, filters).collect { batch = it }
                                    true
                                }
                            status =
                                when {
                                    !available(url) -> Outcome.AuthRequired
                                    finished == true -> Outcome.Finished
                                    else -> Outcome.Timeout
                                }
                        }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        status = Outcome.Failed
                    } finally {
                        report?.record(
                            phase,
                            status,
                            android.os.SystemClock.elapsedRealtime() - began,
                            batch.size,
                        )
                    }
                    val verified = mutableListOf<Event>()
                    for (chunk in batch.take(200).chunked(20)) {
                        ensureActive()
                        val accepted = chunk.filter { e ->
                            val existing = snapshot?.get(e.id)
                            if (existing != null) {
                                if (filters.any { it.match(existing) }) verified.add(existing)
                                return@filter false
                            }
                            e.content.length < 300000 &&
                                e.tags.size <= 5000 &&
                                e.createdAt <= now() + 300 &&
                                filters.any { it.match(e) } &&
                                e.valid()
                        }
                        if (accepted.isEmpty()) continue
                        store.cache(
                            accepted.map {
                                Cached(
                                    it.id,
                                    it.toJson(),
                                    url,
                                    now(),
                                    it.kind,
                                    it.pubKey,
                                    it.createdAt,
                                    org.json
                                        .JSONArray(it.tags.map { row -> row.toList() })
                                        .toString(),
                                )
                            }
                        )
                        accepted.forEach { snapshot?.put(it.id, it) }
                        verified.addAll(accepted)
                    }
                    val confirmed =
                        verified.filter { it.kind == 3 || it.kind == 10002 }.map { it.id }
                    if (confirmed.isNotEmpty()) store.confirm(confirmed, now())
                    verified
                }
            }
            .awaitAll()
            .flatten()
            .latest()
    }

    private suspend fun outbox(authors: List<String>): List<String> {
        if (authors.isEmpty()) return fallback
        val cached =
            if (snapshot == null) emptySet()
            else
                store
                    .recentAuthors(10002, authors, now() - 86400)
                    .intersect(
                        snapshot.values.filter { it.kind == 10002 }.map { it.pubKey }.toSet()
                    )
        val missing = authors.filterNot { it in cached }
        if (missing.isNotEmpty())
            query(
                fallback,
                missing.chunked(80).map {
                    Filter(authors = it, kinds = listOf(10002), limit = it.size)
                },
                Phase.Directory,
            )
        return routes(authors, buildEvents())
    }

    private fun routes(authors: List<String>, events: List<Event>): List<String> {
        val writes =
            events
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
                .packs()
                .filter { it.kind in packKinds }
                .sortedByDescending { e -> seeds.any { it.aTag() == e.address } }
                .take(12)
                .flatMap { listOf(it.pubKey) + it.members().take(8) }
                .distinct()
        profiles(people)
        val sample = store.packs().take(5).flatMap { it.members().take(6) }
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

    suspend fun importSeed(
        identity: PublicIdentity,
        label: String,
        refresh: Boolean = false,
    ): ImportSummary {
        val list = seedEvent(identity, refresh)
        return if (refresh) store.refreshSeed(list) else store.applySeed(list, label)
    }

    suspend fun curatorPreview(identity: PublicIdentity): Boolean {
        val key = identity.key
        val urls = (identity.relays.take(1) + outbox(listOf(key))).distinct()
        query(
            urls,
            listOf(
                Filter(authors = listOf(key), kinds = weights.keys.toList(), limit = 50),
                Filter(authors = listOf(key), kinds = listOf(0), limit = 1),
            ),
            Phase.Activity,
        )
        return store.activity(weights.keys.toList(), listOf(key), now() - 30 * 86400L).any { row ->
            if (row.negative()) return@any false
            val tags = org.json.JSONArray(row.tags)
            (0 until tags.length()).any hasTarget@{ i ->
                val pair = tags.optJSONArray(i) ?: return@hasTarget false
                when (pair.optString(0)) {
                    "e" -> pubkeyPattern.matches(pair.optString(1))
                    "a" -> pair.optString(1).startsWith("30023:")
                    else -> false
                }
            }
        }
    }

    suspend fun seedEvent(identity: PublicIdentity, refresh: Boolean = false): Event {
        val key = identity.key
        // A single REQ can resolve both records on a fallback or NIP-05 relay.
        val first = (identity.relays.take(1) + fallback).distinct().take(3)
        val found = query(first, seedFilters(key))
        val cached = store.authored(listOf(3, 10002), listOf(key))
        var received = found.any { it.kind == 3 }
        if (!received) {
            val remaining =
                (routes(listOf(key), cached) + identity.relays).distinct() - first.toSet()
            for (batch in remaining.chunked(3)) {
                if (query(batch, seedFilters(key)).any { it.kind == 3 }) {
                    received = true
                    break
                }
            }
        }
        val list =
            (if (found.any { it.kind == 3 }) cached
                else store.authored(listOf(3, 10002), listOf(key)))
                .firstOrNull {
                    it.kind == 3 && it.pubKey == key
                }
                ?: throw ImportProblem(
                    "Public key found, but no verified follow list was available. Retry or check fallback relays in Settings."
                )
        if (refresh) {
            if (!received) throw ImportProblem("No verified reply. This source is unchanged.")
        }
        return list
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
        relayWaitMs = 5500L
        val ids = cards.map { it.id }.toSet()
        val cached =
            snapshot
                ?: (store.related(ids.toList()) + store.kinds(listOf(0)).decode()).associateBy {
                    it.id
                }
        val notes = ids.mapNotNull { cached[it] }
        val refs = notes.flatMap { references(it.content) }
        val quotes = refs.filterNot { it.profile }.map { it.hex }.distinct().take(40)
        val local = store.related(quotes.filterNot { it in cached }).associateBy { it.id }
        val missing = quotes.filterNot { it in cached || it in local }
        val initial = notes + quotes.mapNotNull { cached[it] ?: local[it] }
        fun people(events: List<Event>) =
            (events.map { it.pubKey } +
                    events.flatMap { references(it.content) }.filter { it.profile }.map { it.hex })
                .distinct()
        suspend fun loadProfiles(keys: List<String>) {
            if (keys.isEmpty()) return
            val recent = store.recentAuthors(0, keys, now() - 7 * 86400L).toSet()
            val needed = keys.filterNot { it in recent }
            if (needed.isEmpty()) return
            query(
                (routes(needed, cached.values.toList()).take(1) + fallback).distinct(),
                listOf(Filter(authors = needed, kinds = listOf(0), limit = needed.size)),
                Phase.Profiles,
            )
        }
        val first = (people(initial) + cards.mapNotNull { it.curator }).distinct().take(100)
        coroutineScope {
            launch { loadProfiles(first) }
            if (missing.isNotEmpty()) {
                val resolved =
                    query(
                        fallback,
                        listOf(
                            Filter(ids = missing, kinds = listOf(1, 30023), limit = missing.size)
                        ),
                        Phase.Quotes,
                    )
                loadProfiles((people(resolved) - first.toSet()).take(100 - first.size))
            }
        }
    }

    suspend fun fetch(
        people: List<String>,
        manual: Boolean = false,
        offset: Int = 0,
        resetAt: Long = 0,
    ) {
        val trusted =
            store.actions().trusted().toList().let { keys ->
                if (keys.size <= 80) keys else List(80) { keys[(offset + it) % keys.size] }
            }
        if ((people.isEmpty() && trusted.isEmpty()) || fallback.isEmpty()) return
        val batches = authorBatches(people, offset)
        val authors = batches.flatten()
        val includeGraph =
            authors.isNotEmpty() &&
                store.actions().any { it.kind in weights && it.createdAt > resetAt }
        if (manual || !includeGraph) relayWaitMs = 2000L
        val urls = outbox((authors + trusted).distinct())
        // Bound slow relay batches individually so curator activity and its referenced
        // posts can be resolved before the overall deadline.
        relayWaitMs =
            when {
                manual && includeGraph -> 2500L
                !includeGraph -> 3500L
                else -> 5500L
            }
        val directory = buildEvents().filter { it.kind == 10002 }
        // Give every batch a first attempt before retrying on a second relay.
        val plans = batches.mapIndexed { index, batch ->
            val preferred = routes(batch, directory).filterNot { it in fallback }
            val backups =
                fallback.drop(index % fallback.size) + fallback.take(index % fallback.size)
            val destinations =
                (preferred.take(1) + backups + preferred.drop(1)).distinct().filter(::available)
            val needed =
                if (includeGraph)
                    batch.toSet() - store.recentAuthors(3, batch, now() - 86400).toSet()
                else emptySet()
            val filters =
                postFilters(batch, false) +
                    needed.chunked(80).map { Filter(authors = it, kinds = listOf(3), limit = 20) }
            destinations.take(if (batches.size == 1) 3 else 2).map { it to filters }
        }
        val requests = (0..2).flatMap { i -> plans.mapNotNull { it.getOrNull(i) } }
        // A cached second hop lets both branches run immediately. With a cold graph,
        // wait for the first post batch to supply the missing follow lists.
        val known = if (includeGraph) buildEvents().secondDegree(authors) else emptyList()
        coroutineScope {
            val posts = async { request(requests, Phase.Posts) }
            if (includeGraph || trusted.isNotEmpty()) {
                val second =
                    if (!includeGraph || trusted.isNotEmpty()) known
                    else
                        known.ifEmpty {
                            posts.await()
                            buildEvents().secondDegree(authors)
                        }
                fetchActivity(if (includeGraph) authors else emptyList(), second, urls, trusted)
            }
            posts.await()
        }
    }

    private suspend fun fetchActivity(
        authors: List<String>,
        second: List<String>,
        urls: List<String>,
        trusted: List<String>,
    ) {
        val curators = (authors + second) - trusted.toSet()
        val priority =
            if (trusted.isEmpty()) emptyList()
            else listOf(Filter(authors = trusted, kinds = weights.keys.toList(), limit = 60))
        val preferred =
            if (trusted.isEmpty()) emptyList() else routes(trusted, buildEvents()).take(1)
        val activity =
            query(
                    preferred +
                        (if (second.isEmpty()) urls
                        else (urls.take(1) + outbox(second) + urls).distinct()),
                    priority +
                        curators.chunked(80).map {
                            Filter(
                                authors = it,
                                kinds = weights.keys.toList(),
                                limit =
                                    (if (trusted.isEmpty()) 150 else 100) /
                                        ((curators.size + 79) / 80),
                            )
                        },
                    Phase.Activity,
                )
                .filter {
                    it.createdAt >= now() - 30 * 86400L &&
                        !(it.kind == 7 && it.content.negativeReaction())
                }
                .sortedByDescending { it.pubKey in trusted }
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
            Phase.References,
        )
    }
}
