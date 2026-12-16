package org.diakrisis.app

import android.content.Context
import androidx.core.content.edit
import androidx.work.*
import com.vitorpamplona.quartz.nip01Core.core.Event
import java.time.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val weights = mapOf(7 to 1, 6 to 2, 16 to 2, 10003 to 3, 30003 to 3, 9802 to 4)

fun List<Event>.secondDegree(authors: List<String>) = filter {
    it.kind == 3 && it.pubKey in authors
}
    .flatMap { it.members() }
    .distinct()
    .filterNot { it in authors }
    .take(60)

fun List<Pair<String, Int>>.signals() =
    groupBy({ it.first }, { it.second }).mapValues { it.value.max() }

fun recommend(db: Store, events: List<Event>, authors: List<String>, size: Int): List<Card> {
    val notes = events.filter { it.standalone() }
    val eligible = notes.map { it.id }.toSet()
    val ids = notes.filter { it.kind == 30023 }.associate { it.address to it.id }
    val mine =
        db.actions()
            .mapNotNull { action ->
                weights[action.kind]?.let { (ids[action.address] ?: action.target) to it }
            }
            .signals()
    val graph = (authors + events.secondDegree(authors)).toSet()
    val public =
        events
            .filter { it.pubKey in graph && it.kind in weights }
            .groupBy { it.pubKey }
            .mapValues { (_, actions) ->
                actions
                    .flatMap { e ->
                        (e.values("e") + e.values("a").mapNotNull { ids[it] }).map {
                            it to weights.getValue(e.kind)
                        }
                    }
                    .signals()
            }
    return edition(
        size,
        db.slots().map { it.card }.filter { it.id in eligible },
        notes.map { Candidate(it.id, it.pubKey, it.createdAt, it.kind == 30023) },
        authors.toSet(),
        mine,
        public,
        now(),
    )
}

fun Context.schedule() =
    Schedule(prefs().getString("times", "07:00,19:00")!!.split(",").map(LocalTime::parse))

fun Context.plan() {
    val slot = schedule().next(ZonedDateTime.now())
    val request =
        OneTimeWorkRequestBuilder<BuildEdition>()
            .setInitialDelay((slot - now()).coerceAtLeast(1), TimeUnit.SECONDS)
            .setInputData(workDataOf("slot" to slot))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
    WorkManager.getInstance(this)
        .enqueueUniqueWork("scheduled-$slot", ExistingWorkPolicy.KEEP, request)
    prefs().edit { putLong("planned", slot) }
}

fun Context.requestEdition(): java.util.UUID {
    val work =
        OneTimeWorkRequestBuilder<BuildEdition>()
            .addTag("manual")
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
    WorkManager.getInstance(this)
        .enqueueUniqueWork("requested", ExistingWorkPolicy.KEEP, work)
        .result
        .get()
    return work.id
}

class BuildEdition(private val context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    companion object {
        private val lock = Mutex()
    }

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val timed = inputData.getLong("slot", 0)
                val prefs = context.prefs()
                if (timed != 0L && timed != prefs.getLong("planned", 0))
                    return@withLock Result.success()
                val db = Library.open(context)
                val store = db.store()
                val current = store.current()?.scheduled ?: 0
                val slot =
                    when {
                        timed != 0L -> timed
                        current == 0L -> now()
                        else ->
                            context.schedule().early(ZonedDateTime.now(), current)
                                ?: return@withLock Result.failure()
                    }
                if (timed != 0L) context.plan()
                if (slot <= current) return@withLock Result.success()
                val events = store.read()
                val seeds = context.starters().map { it.aTag() }
                val authors =
                    store
                        .follows()
                        .map { it.pubkey }
                        .ifEmpty {
                            events
                                .filter { it.kind in packKinds }
                                .sortedByDescending { it.address in seeds }
                                .take(3)
                                .flatMap { it.members().take(30) }
                                .distinct()
                        }
                if (authors.isEmpty()) return@withLock Result.failure()
                setProgress(workDataOf("stage" to "Finding notes and articles…"))
                Relays(context, store).use { relays ->
                    withTimeoutOrNull(if (current == 0L) 16000L else 30000L) {
                        relays.fetch(authors, current == 0L)
                    }
                    setProgress(workDataOf("stage" to "Putting your edition together…"))
                    val size = prefs.getInt("size", 25)
                    val fresh = store.read()
                    db.runInTransaction {
                        val cards = recommend(store, fresh, authors, size)
                        if (cards.isNotEmpty() || (current != 0L && timed != 0L))
                            store.replace(Issue(slot, now(), size), cards)
                        store.prune(now() - prefs.getInt("days", 30) * 86400L)
                    }
                    if (store.current()?.scheduled != slot) Result.failure()
                    else {
                        val advance = if (authors.size > 720) 720 else 79
                        prefs.edit {
                            putInt(
                                "sourceOffset",
                                (prefs.getInt("sourceOffset", 0) + advance).mod(authors.size),
                            )
                        }
                        if (timed == 0L) context.plan()
                        setProgress(workDataOf("stage" to "Loading names and quoted notes…"))
                        withTimeoutOrNull(12000L) {
                            relays.enrich(store.slots().map { it.card })
                            prefs.edit { putLong("resolvedIssue", slot) }
                        }
                        Result.success()
                    }
                }
            }
        }
}
