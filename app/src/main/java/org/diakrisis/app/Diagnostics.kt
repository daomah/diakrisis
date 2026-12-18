package org.diakrisis.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.os.SystemClock.elapsedRealtime
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.edit
import androidx.work.WorkInfo

internal fun stopLabel(reason: Int) =
    when (reason) {
        WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "Network constraint"
        WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "Battery constraint"
        WorkInfo.STOP_REASON_CANCELLED_BY_APP -> "Cancelled by app"
        WorkInfo.STOP_REASON_PREEMPT -> "Preempted"
        WorkInfo.STOP_REASON_TIMEOUT -> "Android timeout"
        WorkInfo.STOP_REASON_DEVICE_STATE -> "Device state"
        WorkInfo.STOP_REASON_QUOTA -> "Android quota"
        WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> "Background restriction"
        WorkInfo.STOP_REASON_APP_STANDBY -> "App standby"
        WorkInfo.STOP_REASON_USER -> "Stopped by user"
        else -> "Reason unavailable"
    }

enum class Outcome {
    Finished,
    Timeout,
    Failed,
    Cancelled,
    AuthRequired,
}

enum class Phase {
    Directory,
    Posts,
    Activity,
    References,
    Quotes,
    Profiles,
    Other,
}

enum class Step {
    Cache,
    Fetch,
    Preparation,
    Curators,
    Topics,
    Ranking,
    Saving,
    Pruning,
    Enrichment,
}

// Fixed labels and numbers only. No URLs, filters, event data, exception messages or wall times.
class BuildReport {
    private val start = elapsedRealtime()
    private var last = start
    private val steps = mutableListOf<String>()
    private val requests = mutableListOf<String>()

    fun buildType(test: Boolean, scheduled: Boolean, attempt: Int, recovery: Boolean = false) {
        val kind =
            when {
                test -> "Test"
                recovery -> "Overdue recovery"
                scheduled -> "Scheduled"
                else -> "Manual"
            }
        steps.add("$kind build · Attempt ${attempt+1}")
    }

    fun previousStop(label: String) {
        steps.add("Previous scheduled interruption · $label")
    }

    fun interrupted(label: String, saved: Boolean) {
        steps.add(
            if (saved) "Enrichment interrupted · $label"
            else "List unchanged · Interrupted · $label"
        )
    }

    fun failed(reason: String) {
        steps.add("List unchanged · $reason")
    }

    fun queued(requested: Long, dispatched: Long, started: Long) {
        if (requested in 0..dispatched) steps.add("Start delay · ${dispatched-requested} ms")
        steps.add("Build lock · ${started-dispatched} ms")
    }

    fun ready(ms: Long) {
        steps.add("List ready · $ms ms")
    }

    fun step(step: Step) {
        val now = elapsedRealtime()
        steps.add("$step · ${now-last} ms")
        last = now
    }

    @Synchronized
    fun record(phase: Phase, outcome: Outcome, ms: Long, count: Int) {
        if (requests.size < 24) requests.add("$phase · $outcome · $ms ms · $count events")
    }

    fun render() =
        (listOf("Diakrisis ${BuildConfig.VERSION_NAME}") + steps + requests).joinToString("\n")
}

@Composable
fun ReportButton(c: Context, building: Boolean) {
    val prefs = c.prefs()
    var report by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    if (!building && prefs.contains("localReport"))
        TextButton({
            report = prefs.getString("localReport", null)
            copied = false
        }) {
            Text("Review build report")
        }
    report?.let { data ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text("Last build report") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Only the latest report is kept on this device. Copying puts these details on the system clipboard.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(data, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton({
                    val clip = ClipData.newPlainText("Diakrisis build", data)
                    clip.description.extras =
                        PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                    c.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                    copied = true
                }) {
                    Text(if (copied) "Copied" else "Copy report")
                }
            },
            dismissButton = {
                Row {
                    TextButton({
                        prefs.edit {
                            remove("localReport")
                            remove("interrupted")
                        }
                        report = null
                    }) {
                        Text("Delete")
                    }
                    TextButton({ report = null }) { Text("Close") }
                }
            },
        )
    }
}
