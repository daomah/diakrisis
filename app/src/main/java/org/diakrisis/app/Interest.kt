package org.diakrisis.app

import kotlin.math.*

// All features come from the local cache. No topic or private target is sent to a relay.
private val words = Regex("""[\p{L}][\p{L}\p{N}]{3,35}""")
private val ignore =
    setOf(
        "this",
        "that",
        "some",
        "have",
        "them",
        "they",
        "from",
        "with",
        "what",
        "when",
        "your",
        "just",
        "will",
        "about",
        "there",
        "their",
        "then",
        "would",
        "which",
        "could",
        "more",
        "into",
        "been",
        "because",
        "were",
        "than",
        "also",
        "only",
        "should",
        "like",
        "very",
        "these",
        "make",
        "other",
        "much",
        "really",
        "here",
        "does",
        "after",
        "where",
        "https",
        "nostr",
    )
private val greeting = Regex("""(?i)\s*(gm|gn|good morning|good night|hello|hi)[\p{P}\p{S}\s]*""")

fun topics(text: String): Set<String> {
    val prose = token.replace(webPattern.replace(text.take(8000), " "), " ").lowercase()
    return words.findAll(prose).map { it.value }.filterNot { it in ignore }.take(160).toSet()
}

data class Evidence(val multiplier: Double, val reasons: List<String>)

class Interest(documents: List<Candidate>, mine: Signals) {
    private val byId = if (mine.isEmpty()) emptyMap() else documents.associateBy { it.id }
    private val frequency =
        if (mine.isEmpty()) emptyMap()
        else documents.asSequence().flatMap { it.terms }.groupingBy { it }.eachCount()
    private val idf = frequency.mapValues { ln((documents.size + 1.0) / (it.value + 1.0)) + 1 }
    private val authors = mutableMapOf<String, Int>()
    private val interest = mutableMapOf<String, Double>()

    init {
        mine.forEach { (id, w) ->
            val item = byId[id] ?: return@forEach
            authors[item.author] = (authors[item.author] ?: 0) + w
            val scale = w / sqrt(item.terms.size.coerceAtLeast(1).toDouble())
            item.terms.forEach { word ->
                interest[word] = (interest[word] ?: 0.0) + scale * idf.getValue(word)
            }
        }
    }

    private fun matches(item: Candidate) =
        item.terms
            .mapNotNull { term ->
                interest[term]?.let { term to it }
            }
            .sortedByDescending { it.second }
            .take(4)

    // A small secondary signal when two readers kept different posts on the same topics.
    fun thematicOverlap(actions: Signals): Double {
        if (interest.isEmpty()) return 0.0
        var shared = 0.0
        var total = 0
        actions.forEach { (id, weight) ->
            val item = byId[id] ?: return@forEach
            total += weight
            if (item.terms.size >= 3) {
                val common = item.terms.count { it in interest }
                if (common >= 2) shared += weight * common.toDouble() / item.terms.size
            }
        }
        return 0.15 * shared / total.coerceAtLeast(1)
    }

    fun evidence(item: Candidate): Evidence {
        val reasons = mutableListOf<String>()
        val author = authors[item.author] ?: 0
        val terms = matches(item)
        val authorBoost = 1 + 2.0 * author / (author + 6)
        if (author > 0) reasons += "You’ve acted on this author’s work before."
        val strength = terms.sumOf { it.second }
        if (terms.isNotEmpty())
            reasons +=
                "Related to your interest in " + terms.take(2).joinToString(", ") { it.first } + "."
        val topicBoost = 1 + 1.5 * strength / (strength + 6)
        val content = item.text.trim()
        val format =
            when {
                item.article -> {
                    reasons += "Long-form articles get extra weight."
                    1.8
                }
                greeting.matches(content) -> 0.35
                webLink(content) && !content.substringBefore('?').endsWithImage() -> 0.55
                item.terms.size >= 12 && webPattern.containsMatchIn(content) -> {
                    reasons += "The link includes substantial commentary, which raised its rank."
                    1.22
                }
                item.terms.size >= 24 -> {
                    reasons += "The length and variety of the text raised its rank."
                    1.16
                }
                else -> 1.0
            }
        return Evidence(authorBoost * topicBoost * format, reasons)
    }
}

private fun String.endsWithImage() =
    substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif")

data class Scored(val card: Card, val candidate: Candidate, val score: Double)

// Penalize near-identical stories, without imposing an author quota.
fun varied(items: List<Scored>, count: Int, prior: List<Candidate>): List<Scored> {
    val pool = items.toMutableList()
    val chosen = mutableListOf<Scored>()
    val used = prior.toMutableList()
    val repeats = mutableSetOf<String>()
    var checked = 0
    while (chosen.size < count && pool.isNotEmpty()) {
        while (checked < used.size) {
            val previous = used[checked++]
            if (previous.text.isBlank()) continue
            for (other in pool) {
                val candidate = other.candidate
                val near =
                    previous.terms.size >= 6 &&
                        candidate.terms.size >= 6 &&
                        previous.terms.count { it in candidate.terms } >=
                            .8 * max(previous.terms.size, candidate.terms.size)
                if (near || previous.text.trim().equals(candidate.text.trim(), true))
                    repeats += candidate.id
            }
        }
        val next = pool.maxBy { it.score * if (it.candidate.id in repeats) .25 else 1.0 }
        pool.remove(next)
        chosen.add(next)
        used.add(next.candidate)
    }
    return chosen
}
