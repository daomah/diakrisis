package org.diakrisis.app

import android.content.Context
import android.os.SystemClock.elapsedRealtime
import androidx.core.content.edit
import androidx.work.*
import com.vitorpamplona.quartz.nip01Core.core.Event
import java.time.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val weights = mapOf(7 to 1, 6 to 2, 16 to 2, 10003 to 3, 30003 to 3, 9802 to 4)

fun List<Event>.secondDegree(authors: List<String>): List<String> {
    val direct = authors.toHashSet()
    return asSequence()
        .filter { it.kind == 3 && it.pubKey in direct }
        .flatMap { it.tags.asSequence() }
        .filter { it.firstOrNull() == "p" }
        .mapNotNull { it.getOrNull(1) }
        .filter { it !in direct && pubkeyPattern.matches(it) }
        .distinct()
        .take(60)
        .toList()
}

fun List<Pair<String, Int>>.signals() =
    groupBy({ it.first }, { it.second }).mapValues { it.value.max() }

// These projections are local ranking inputs, never signed events.
fun String.negativeReaction() = trim() == "-" || trim().startsWith("👎")

data class ActivityTags(
    val pubkey: String,
    val kind: Int,
    val tags: String,
    val reactionJson: String?,
) {
    fun negative(): Boolean {
        val json = reactionJson ?: return false
        if ("-" !in json && "👎" !in json && "\\u" !in json) return false
        return runCatching { org.json.JSONObject(json).optString("content").negativeReaction() }
            .getOrDefault(false)
    }
}

fun Store.curatorSignals(
    keys: List<String>,
    ids: Map<String, String>,
    since: Long,
): Map<String, Signals> {
    if (keys.isEmpty()) return emptyMap()
    val seen = hashSetOf<Triple<String, Int, String>>()
    val result = mutableMapOf<String, MutableMap<String, Int>>()
    for (row in activity(weights.keys.toList(), keys, since)) {
        if (row.negative()) continue
        val tags = org.json.JSONArray(row.tags)
        val targets = mutableListOf<String>()
        var identifier: String? = null
        for (i in 0 until tags.length()) {
            val pair = tags.optJSONArray(i) ?: continue
            if (pair.length() < 2) continue
            val value = pair.optString(1)
            when (pair.optString(0)) {
                "e" -> targets.add(value)
                "a" -> ids[value]?.let { targets.add(it) }
                "d" -> if (identifier == null) identifier = value
            }
        }
        if (row.kind == 10003 || row.kind == 30003) {
            val key =
                Triple(row.pubkey, row.kind, if (row.kind == 10003) "" else identifier.orEmpty())
            if (!seen.add(key)) continue
        }
        val signals = result.getOrPut(row.pubkey) { mutableMapOf() }
        for (target in (if (row.kind == 7) targets.takeLast(1) else targets)) signals[target] =
            maxOf(signals[target] ?: 0, weights.getValue(row.kind))
    }
    return result
}

fun recommend(
    db: Store,
    events: List<Event>,
    authors: List<String>,
    size: Int,
    sources: Sources = Sources(),
    testList: Boolean = false,
    offset: Int = 0,
    resetAt: Long = 0,
    report: BuildReport? = null,
): List<Card> {
    val notes = events.filter { it.standalone() }
    val shown = db.history().toHashSet()
    val eligible = notes.map { it.id }.toSet()
    val ids = notes.filter { it.kind == 30023 }.associate { it.address to it.id }
    val preferences = db.actions()
    val trusted = preferences.trusted()
    val mine =
        preferences
            .filter { it.createdAt > resetAt }
            .mapNotNull { action ->
                weights[action.kind]?.let { (ids[action.address] ?: action.target) to it }
            }
            .signals()
    val batch = authorBatches(authors, offset).flatten()
    val graph = if (mine.isEmpty()) emptyList() else (batch + events.secondDegree(batch)).distinct()
    val since = now() - 30 * 86400L
    val public =
        db.curatorSignals(graph, ids, since) +
            trusted
                .chunked(80)
                .flatMap { db.curatorSignals(it, ids, since).entries }
                .associate { it.toPair() }
    val targets = public.values.flatMap { it.keys }.toSet()
    val feedbackIds = preferences.filter { it.kind == LESS }.map { it.target }.toSet()
    val names =
        db.authored(listOf(0), public.keys.toList())
            .mapNotNull { profile ->
                val data =
                    runCatching { org.json.JSONObject(profile.content) }.getOrNull()
                        ?: return@mapNotNull null
                val name =
                    data
                        .optString("display_name")
                        .ifBlank { data.optString("name") }
                        .trim()
                        .take(48)
                if (name.isEmpty()) null else profile.pubKey to name
            }
            .toMap()
    val followed = authors.toHashSet()
    val previous =
        if (testList || db.current()?.testList == true) emptyList()
        else db.slots().map { it.card }.filter { it.id in eligible }
    val carry = previous.filter { !it.seen && !it.rolled }.map { it.id }.toSet()
    // Once personalized, preserve the full corpus for term frequencies and overlap.
    val documents =
        if (mine.isNotEmpty()) notes
        else
            notes.filter {
                it.id in carry ||
                    it.id in targets ||
                    it.id in feedbackIds ||
                    (it.pubKey in followed && it.id !in shown)
            }
    report?.step(Step.Curators)
    return edition(
        size,
        previous,
        documents
            .map {
                Candidate(
                    it.id,
                    it.pubKey,
                    it.createdAt,
                    it.kind == 30023,
                    if (it.sensitive()) "" else it.content.take(8000),
                    if (it.sensitive()) emptyList() else it.values("t"),
                )
            }
            .also { report?.step(Step.Topics) },
        followed,
        mine,
        public,
        now(),
        shown,
        names +
            preferences
                .filter { it.kind == TRUST && it.content.isNotBlank() }
                .associate { it.target to it.content },
        sources,
        trusted,
        preferences.filter { it.createdAt > resetAt },
    )
}

fun Context.schedule() =
    Schedule(prefs().getString("times", "07:00,19:00")!!.split(",").map(LocalTime::parse))

fun Context.plan(slot: Long = schedule().next(ZonedDateTime.now())) {
    val request =
        OneTimeWorkRequestBuilder<BuildEdition>()
            .setInitialDelay((slot - now()).coerceAtLeast(0), TimeUnit.SECONDS)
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

fun recoverySlot(planned: Long, current: Long, now: Long, next: Long): Long? =
    when {
        current == 0L -> null
        planned > current && planned <= now -> planned
        else -> next
    }

internal val alphaTesting
    get() = BuildConfig.DEBUG && BuildConfig.VERSION_NAME.contains("-alpha.")

fun slotForBuild(
    schedule: Schedule,
    clock: ZonedDateTime,
    current: Long,
    timed: Long,
    testList: Boolean = false,
): Long? =
    when {
        testList -> current.takeIf { alphaTesting && timed == 0L && it != 0L }
        timed != 0L -> timed.takeIf { it > current }
        current == 0L -> clock.toEpochSecond()
        else -> schedule.early(clock, current)
    }

suspend fun Context.reconcile() =
    withContext(Dispatchers.IO) {
        BuildEdition.lock.withLock {
            val time = ZonedDateTime.now()
            val current = Library.open(this@reconcile).store().current()?.scheduled ?: 0L
            recoverySlot(
                    prefs().getLong("planned", 0),
                    current,
                    time.toEpochSecond(),
                    schedule().next(time),
                )
                ?.let { plan(it) }
        }
    }

private fun Context.batteryReady(): Boolean {
    val battery = getSystemService(android.os.BatteryManager::class.java) ?: return false
    return battery.isCharging ||
        battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) in 16..100
}

// Before Android 12 expedited workers require a foreground service and notification.
// WorkManager disallows a battery constraint on expedited work, so check again on entry.
internal fun manualWork(priority: Boolean, testList: Boolean = false): OneTimeWorkRequest =
    OneTimeWorkRequestBuilder<BuildEdition>()
        .addTag("manual")
        .setInputData(
            workDataOf(
                "requestedAt" to elapsedRealtime(),
                "priority" to priority,
                "testList" to testList,
            )
        )
        .apply {
            if (priority) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            else setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
        }
        .build()

fun Context.requestEdition(testList: Boolean = false): java.util.UUID {
    val work = manualWork(android.os.Build.VERSION.SDK_INT >= 31 && batteryReady(), testList)
    WorkManager.getInstance(this)
        .enqueueUniqueWork("requested", ExistingWorkPolicy.KEEP, work)
        .result
        .get()
    return work.id
}

class BuildEdition(private val context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    companion object {
        internal val lock = Mutex()
    }

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val dispatched = elapsedRealtime()
            lock.withLock {
                if (inputData.getBoolean("priority", false) && !context.batteryReady())
                    return@withLock Result.retry()
                val started = elapsedRealtime()
                val requested = inputData.getLong("requestedAt", -1)
                val timed = inputData.getLong("slot", 0)
                val prefs = context.prefs()
                if (timed != 0L && timed != prefs.getLong("planned", 0))
                    return@withLock Result.success()
                val db = Library.open(context)
                val store = db.store()
                val previous = store.current()
                val current = previous?.scheduled ?: 0
                val testList = inputData.getBoolean("testList", false)
                if (timed != 0L) context.plan()
                val slot =
                    slotForBuild(context.schedule(), ZonedDateTime.now(), current, timed, testList)
                        ?: return@withLock if (timed != 0L) Result.success() else Result.failure()

                val report = BuildReport()
                report.queued(requested, dispatched, started)
                try {
                    val seeds = context.starters().map { it.aTag() }
                    val rows = store.follows()
                    val trusted = store.actions().trusted()
                    val packs = store.packs()
                    val sources =
                        if (rows.isNotEmpty() || trusted.isNotEmpty())
                            store
                                .sources(context, rows, packs)
                                .enabled(
                                    prefs.getStringSet("disabledSources", emptySet()).orEmpty()
                                )
                        else {
                            val starters = packs.sortedByDescending { it.address in seeds }.take(3)
                            Sources(
                                starters
                                    .map { pack ->
                                        Source(
                                            "Starter pack · " +
                                                pack.title.ifBlank { "Untitled" } +
                                                " · " +
                                                pack.pubKey.take(8)
                                        ) to pack.members().take(30).toSet()
                                    }
                                    .groupBy({ it.first }, { it.second })
                                    .mapValues { it.value.flatten().toSet() }
                            )
                        }
                    val active = sources.keys
                    val authors =
                        if (rows.isEmpty()) active.toList()
                        else rows.map { it.pubkey }.filter { it in active }
                    if (authors.isEmpty() && trusted.isEmpty()) return@withLock Result.failure()
                    val offsetKey = if (testList) "testOffset" else "sourceOffset"
                    val offset = prefs.getInt(offsetKey, 0)
                    val resetAt = prefs.getLong("resetAt", 0)
                    val events = store.forRanking(authors, offset, resetAt)
                    report.step(Step.Cache)
                    val fetching = elapsedRealtime()
                    setProgress(workDataOf("stage" to "Finding notes and articles…"))
                    Relays(context, store, events, report).use { relays ->
                        withTimeoutOrNull(if (current == 0L) 16000L else 30000L) {
                            relays.fetch(
                                authors,
                                manual = timed == 0L,
                                offset = offset,
                                resetAt = resetAt,
                            )
                        }
                        report.step(Step.Fetch)
                        val ranking = elapsedRealtime()
                        setProgress(workDataOf("stage" to "Preparing your reading list…"))
                        val size = prefs.getInt("size", 25)
                        val fresh = relays.buildEvents()
                        report.step(Step.Preparation)
                        val cards =
                            recommend(
                                store,
                                fresh,
                                authors,
                                size,
                                sources,
                                testList,
                                offset,
                                resetAt,
                                report,
                            )
                        report.step(Step.Ranking)
                        // Give each test list its own pager and timing identity.
                        val built = maxOf(now(), (previous?.built ?: 0L) + 1)
                        val replaceList = cards.isNotEmpty() || (current != 0L && timed != 0L)
                        db.runInTransaction {
                            if (replaceList)
                                store.replace(Issue(slot, built, size, testList = testList), cards)
                            report.step(Step.Saving)
                            store.prune(now() - prefs.getInt("days", 30) * 86400L)
                        }
                        report.step(Step.Pruning)
                        if (!replaceList) Result.failure()
                        else {
                            val advance = if (authors.size > 720) 720 else 79
                            prefs.edit {
                                putInt(
                                    offsetKey,
                                    (offset + advance).mod(maxOf(1, authors.size, trusted.size)),
                                )
                            }
                            val ready = elapsedRealtime()
                            report.ready(
                                ready - (if (requested in 0..dispatched) requested else started)
                            )
                            if (timed == 0L && !testList) context.plan()
                            setProgress(
                                workDataOf(
                                    "ready" to built,
                                    "stage" to "Loading names and quoted notes…",
                                )
                            )
                            withTimeoutOrNull(12000L) {
                                relays.enrich(store.slots().map { it.card })
                                prefs.edit { putLong("resolvedBuild", built) }
                            }
                            report.step(Step.Enrichment)
                            // Keep only the most recent build durations locally. No reading
                            // activity.
                            prefs.edit {
                                putLong("measuredBuild", built)
                                putString(
                                    "buildDetails",
                                    buildDetails(
                                        requested,
                                        started,
                                        fetching,
                                        ranking,
                                        ready,
                                        elapsedRealtime(),
                                        dispatched,
                                    ),
                                )
                            }
                            Result.success()
                        }
                    }
                } finally {
                    prefs.edit { putString("localReport", report.render()) }
                }
            }
        }
}

fun buildDetails(
    requested: Long,
    started: Long,
    fetching: Long,
    ranking: Long,
    ready: Long,
    finished: Long,
    dispatched: Long = started,
): String {
    fun seconds(ms: Long) = java.lang.String.format(java.util.Locale.ROOT, "%.1f s", ms / 1000.0)
    val manual = requested in 0..started
    return listOfNotNull(
            if (manual) "Waiting to start · " + seconds(dispatched - requested) else null,
            if (manual) "Waiting for another build · " + seconds(started - dispatched) else null,
            "Reading cache · " + seconds(fetching - started),
            "Fetching and verifying · " + seconds(ranking - fetching),
            "Selecting and saving · " + seconds(ready - ranking),
            "List ready · " + seconds(ready - if (manual) requested else started),
            "Names and quotes afterward · " + seconds(finished - ready),
        )
        .joinToString("\n")
}
