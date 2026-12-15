package org.diakrisis.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.net.toUri
import com.vitorpamplona.quartz.nip19Bech32.bech32.Bech32
import com.vitorpamplona.quartz.nip19Bech32.entities.NPub
import org.json.JSONObject

class ImportProblem(message: String) : Exception(message)

const val AMBER = "com.greenart7c3.nostrsigner"

fun amberIntent(offline: Boolean = false) =
    Intent(Intent.ACTION_VIEW, "nostrsigner:".toUri())
        .setPackage(if (offline) "$AMBER.offline" else AMBER)
        .putExtra("type", "get_public_key")

fun publicKey(value: String): String {
    val input = value.trim().removePrefix("nostr:")
    if (pubkeyPattern.matches(input.lowercase())) return input.lowercase()
    val bytes = Bech32.decodeBytesOrNull(input, "npub")
    return bytes
        ?.takeIf { it.size == 32 }
        ?.let { NPub.parse(it)?.hex }
        ?.takeIf(pubkeyPattern::matches)
        ?: throw ImportProblem("Invalid public key. Check the full npub and try again.")
}

fun amberKey(code: Int, data: Intent?): String {
    if (code != Activity.RESULT_OK)
        throw ImportProblem(
            "Amber closed without returning a public key. Try again or enter your npub."
        )
    if (data?.getBooleanExtra("rejected", false) == true)
        throw ImportProblem("Amber declined the request. No follows changed.")
    val raw =
        data?.getStringExtra("result")?.takeIf { it.isNotBlank() }
            ?: throw ImportProblem("Amber returned no public key. Try your npub instead.")
    return publicKey(raw)
}

data class PublicIdentity(val key: String, val relays: List<String> = emptyList())

private val nip05Pattern = Regex("""([a-z0-9._-]+)@((?:[a-z0-9-]+\.)+[a-z]{2,})""")

fun Context.identity(
    input: String,
    fetch: (String, Int) -> ByteArray = ::remoteBytes,
): PublicIdentity {
    val value = input.trim().removePrefix("@").lowercase()
    if (value.startsWith("npub1") || value.startsWith("nostr:npub1"))
        return PublicIdentity(publicKey(value))
    val address = if ('@' !in value) "_@$value" else value
    val (name, host) =
        nip05Pattern.matchEntire(address)?.destructured
            ?: throw ImportProblem("Enter a valid npub, name@example.com or domain.")
    val prefs = prefs()
    val cached = prefs.getString(address, null)
    if (
        cached != null &&
            pubkeyPattern.matches(cached) &&
            now() - prefs.getLong("time:$address", 0) in 0 until 86400
    ) {
        return PublicIdentity(
            cached,
            prefs.getStringSet("hints:$address", emptySet()).orEmpty().toList(),
        )
    }
    val response =
        try {
            JSONObject(
                String(
                    fetch("https://$host/.well-known/nostr.json?name=$name", 1_000_000),
                    Charsets.UTF_8,
                )
            )
        } catch (e: Exception) {
            throw ImportProblem(
                "Couldn’t read the NIP-05 record at $host. Check the domain or use your npub."
            )
        }
    val hex =
        response
            .optJSONObject("names")
            ?.optString(name)
            ?.lowercase()
            ?.takeIf(pubkeyPattern::matches)
            ?: throw ImportProblem(
                "No public key for $name at $host. Check the spelling or use your npub."
            )
    val hints = response.optJSONObject("relays")?.optJSONArray(hex)
    val urls =
        (0 until (hints?.length() ?: 0))
            .map { hints!!.optString(it) }
            .filter { it.isRelay() }
            .distinct()
            .take(3)
    prefs.edit {
        putString(address, hex)
        putLong("time:$address", now())
        putStringSet("hints:$address", urls.toSet())
    }
    return PublicIdentity(hex, urls)
}

data class ImportSummary(val found: Int, val added: Int) {
    fun description() =
        when {
            found == 0 -> "This public follow list is empty. Choose a pack or try another identity."
            added == 0 -> "All $found follows were already on this device."
            else ->
                "Added $added new " +
                    (if (added == 1) "follow" else "follows") +
                    " from $found public entries."
        }
}

fun Store.applySeed(event: com.vitorpamplona.quartz.nip01Core.core.Event): ImportSummary {
    val keys = event.members()
    val known = follows().map { it.pubkey }.toSet()
    val additions = keys.filterNot { it in known }
    insert(additions.map { Follow(it, "import:kind3") })
    return ImportSummary(keys.size, additions.size)
}
