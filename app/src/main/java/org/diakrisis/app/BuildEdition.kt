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

fun Schedule.latest(clock: ZonedDateTime): Long =
    (0L..1)
        .flatMap { day ->
            times.map { clock.toLocalDate().minusDays(day).atTime(it).atZone(clock.zone) }
        }
        .filter { it <= clock }
        .max()
        .toEpochSecond()

// The saved list, not the last enqueued request, proves that a slot was consumed.
fun Schedule.pending(current: Long, clock: ZonedDateTime, changed: Long = 0): Long? {
    if (current == 0L) return null
    val last = latest(clock)
    return if (last > maxOf(current, changed)) last
    else next(Instant.ofEpochSecond(maxOf(current, clock.toEpochSecond())).atZone(clock.zone))
}

// Older workers could commit a scheduled list without a single card.
fun effectiveSlot(current: Long, empty: Boolean) =
    if (empty && current > 1) current - 1 else current

fun Context.pendingSlot(current: Long, clock: ZonedDateTime = ZonedDateTime.now()) =
    schedule().pending(current, clock, prefs().getLong("scheduleChanged", 0))

internal fun scheduledWork(slot: Long, recovery: Boolean, priority: Boolean): OneTimeWorkRequest {
    require(!priority || recovery)
    require(!recovery || slot <= now())
    val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
    if (!priority) constraints.setRequiresBatteryNotLow(true)
    return OneTimeWorkRequestBuilder<BuildEdition>()
        .addTag(if (recovery) "overdue" else "scheduled")
        .setInputData(workDataOf("slot" to slot, "recovery" to recovery, "priority" to priority))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
        .setConstraints(constraints.build())
        .apply {
            if (!recovery) setInitialDelay((slot - now()).coerceAtLeast(0), TimeUnit.SECONDS)
            if (priority) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        .build()
}

// Never replace a queued job on resume. It may have started since the state check.
// A due recovery and its original worker share the build lock and saved-slot guard.
fun Context.plan(slot: Long, wake: Boolean = false) {
    val recovery = wake && slot <= now()
    val priority = recovery && android.os.Build.VERSION.SDK_INT >= 31 && batteryReady()
    prefs().edit { putLong("planned", slot) }
    WorkManager.getInstance(this)
        .enqueueUniqueWork(
            if (recovery) "recover-$slot" else "scheduled-$slot",
            ExistingWorkPolicy.KEEP,
            scheduledWork(slot, recovery, priority),
        )
}

internal val alphaTesting
    get() = BuildConfig.DEBUG && BuildConfig.VERSION_NAME.contains("-alpha.")

fun slotForBuild(
    schedule: Schedule,
    clock: ZonedDateTime,
    current: Long,
    timed: Long,
    testList: Boolean = false,
    changed: Long = 0L,
): Long? =
    when {
        testList -> current.takeIf { alphaTesting && timed == 0L && it != 0L }
        timed != 0L -> timed.takeIf { it > current && it <= clock.toEpochSecond() }
        current == 0L -> clock.toEpochSecond()
        current > clock.toEpochSecond() -> null
        else -> schedule.pending(current, clock, changed)
    }

suspend fun Context.reconcile() =
    withContext(Dispatchers.IO) {
        BuildEdition.lock.withLock {
            val time = ZonedDateTime.now()
            val store = Library.open(this@reconcile).store()
            val current = effectiveSlot(store.current()?.scheduled ?: 0L, store.cardCount() == 0)
            val pending = pendingSlot(current, time) ?: return@withLock
            val failed = prefs().getLong("failedSlot", 0)
            val slot = if (pending == failed) schedule().next(time) else pending
            plan(slot, wake = true)
        }
    }

private fun Context.batteryReady(): Boolean {
    val battery = getSystemService(android.os.BatteryManager::class.java) ?: return false
    return battery.isCharging ||
        battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) in 16..100
}

// Before Android 12 expedited workers require a foreground service and notification.
// WorkManager disallows a battery constraint on expedited work, so check again on entry.
internal fun manualWork(
    priority: Boolean,
    testList: Boolean = false,
    expected: Long = -1L,
): OneTimeWorkRequest =
    OneTimeWorkRequestBuilder<BuildEdition>()
        .addTag("manual")
        .setInputData(
            workDataOf(
                "requestedAt" to elapsedRealtime(),
                "expected" to expected,
                "priority" to priority,
                "testList" to testList,
            )
        )
        .apply {
            if (priority) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            else setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
        }
        .build()

fun Context.requestEdition(testList: Boolean = false, expected: Long = -1L): java.util.UUID {
    val work =
        manualWork(android.os.Build.VERSION.SDK_INT >= 31 && batteryReady(), testList, expected)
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
                val recovery = inputData.getBoolean("recovery", false)
                val prefs = context.prefs()
                if (timed != 0L && timed != prefs.getLong("planned", 0))
                    return@withLock Result.success()
                val db = Library.open(context)
                val store = db.store()
                val previous = store.current()
                val current = previous?.scheduled ?: 0
                val testList = inputData.getBoolean("testList", false)
                val clock = ZonedDateTime.now()
                val effective =
                    if (testList) current else effectiveSlot(current, store.cardCount() == 0)
                val pending = context.pendingSlot(effective, clock)
                if (timed != 0L && (pending == null || pending > clock.toEpochSecond())) {
                    pending?.let { context.plan(it) }
                    return@withLock Result.success()
                }
                val expected = inputData.getLong("expected", -1L)
                if (timed == 0L && expected >= 0 && current != expected)
                    return@withLock Result.success()
                val slot =
                    slotForBuild(
                        context.schedule(),
                        clock,
                        effective,
                        if (timed == 0L) 0L else pending ?: timed,
                        testList,
                        prefs.getLong("scheduleChanged", 0),
                    ) ?: return@withLock if (timed != 0L) Result.success() else Result.failure()

                // The original and resume jobs must share the same per-slot retry budget.
                val attempt =
                    if (timed != 0L && prefs.getLong("attemptSlot", 0) == slot)
                        prefs.getInt("attempts", 0)
                    else 0
                val report = BuildReport()
                report.buildType(
                    testList,
                    timed != 0L,
                    if (timed != 0L) attempt else runAttemptCount,
                    recovery,
                )
                val interrupted = prefs.getString("interrupted", null)
                if (interrupted != null) report.previousStop(interrupted)
                prefs.edit {
                    remove("measuredBuild")
                    remove("buildDetails")
                    if (timed != 0L) {
                        putLong("lastScheduled", slot)
                        putString("lastOutcome", "Building…")
                    }
                }
                var committed = false
                fun unsuccessful(reason: String): Result {
                    report.failed(reason)
                    if (timed == 0L) return Result.failure()
                    val retry = attempt < 2 && reason != "No active sources"
                    prefs.edit {
                        putLong("attemptSlot", slot)
                        putInt("attempts", attempt + 1)
                        putLong("lastScheduled", slot)
                        putString(
                            "lastOutcome",
                            reason + if (retry) " · Retry queued" else " · Previous list kept",
                        )
                        if (!retry) putLong("failedSlot", slot)
                    }
                    if (retry) return Result.retry()
                    context.plan(context.schedule().next(ZonedDateTime.now()))
                    return Result.failure()
                }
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
                    if (authors.isEmpty() && trusted.isEmpty())
                        return@withLock unsuccessful("No active sources")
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
                                manual = timed == 0L || recovery,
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
                        val replaceList = cards.isNotEmpty()
                        db.runInTransaction {
                            if (replaceList)
                                store.replace(Issue(slot, built, size, testList = testList), cards)
                            report.step(Step.Saving)
                            store.prune(now() - prefs.getInt("days", 30) * 86400L)
                        }
                        report.step(Step.Pruning)
                        if (!replaceList) unsuccessful("No eligible cards")
                        else {
                            committed = true
                            if (!testList) {
                                prefs.edit {
                                    remove("attemptSlot")
                                    remove("attempts")
                                    remove("failedSlot")
                                    if (
                                        timed != 0L ||
                                            slot <= clock.toEpochSecond() && current != 0L
                                    ) {
                                        putLong("lastScheduled", slot)
                                        putString("lastOutcome", "Ready · ${cards.size} cards")
                                    }
                                }
                                context.pendingSlot(slot)?.let { context.plan(it) }
                            }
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
                } catch (e: CancellationException) {
                    val reason =
                        if (android.os.Build.VERSION.SDK_INT >= 31) stopLabel(stopReason)
                        else "Reason unavailable"
                    report.interrupted(reason, committed)
                    if (timed != 0L && !committed)
                        prefs.edit {
                            putString("lastOutcome", "Interrupted · $reason · Slot still due")
                            putString("interrupted", reason)
                        }
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (committed) Result.success() else unsuccessful("Build failed")
                } finally {
                    prefs.edit {
                        putString("localReport", report.render())
                        if (committed && !testList) remove("interrupted")
                    }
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
