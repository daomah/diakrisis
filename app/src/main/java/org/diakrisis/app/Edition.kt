package org.diakrisis.app

import java.time.*
import kotlin.math.*

data class Schedule(val times: List<LocalTime> = listOf(LocalTime.of(7, 0), LocalTime.of(19, 0))) {
    fun next(now: ZonedDateTime): Long =
        (0L..2)
            .flatMap { day ->
                times.map { now.toLocalDate().plusDays(day).atTime(it).atZone(now.zone) }
            }
            .filter { it > now }
            .min()
            .toEpochSecond()

    fun early(now: ZonedDateTime, current: Long): Long? =
        next(now).takeIf { current <= now.toEpochSecond() }
}

data class Candidate(
    val id: String,
    val author: String,
    val time: Long,
    val article: Boolean = false,
    val text: String = "",
    val hashtags: List<String> = emptyList(),
) {
    val shape = if (article) null else templateShape(text)
    val terms =
        topics(text) + hashtags.take(12).map { it.lowercase().take(32) }.filter { it.isNotBlank() }
}

data class Card(
    val id: String,
    val why: String,
    val window: Boolean = false,
    val rolled: Boolean = false,
    val seen: Boolean = false,
    val curator: String? = null,
)

typealias Signals = Map<String, Int>

fun overlap(a: Signals, b: Signals): Double {
    val all = a.keys + b.keys
    return all.sumOf { min(a[it] ?: 0, b[it] ?: 0) }.toDouble() /
        all.sumOf { max(a[it] ?: 0, b[it] ?: 0) }.coerceAtLeast(1)
}

fun edition(
    size: Int,
    previous: List<Card>,
    candidates: List<Candidate>,
    follows: Set<String>,
    mine: Signals,
    public: Map<String, Signals>,
    now: Long,
    shown: Set<String> = emptySet(),
    names: Map<String, String> = emptyMap(),
    sources: Sources = Sources(),
    trusted: Set<String> = emptySet(),
    preferences: List<LocalAction> = emptyList(),
): List<Card> {
    val feedback = Feedback(preferences, candidates)
    val carry = previous.filter { !it.seen && !it.rolled }.take(size).map { it.copy(rolled = true) }
    val known = previous.map { it.id }.toSet() + shown
    val interest = Interest(candidates, mine)
    val affinity =
        public
            .mapValues { (key, actions) ->
                val learned = max(overlap(mine, actions), interest.thematicOverlap(actions))
                // The direct-follow baseline is .01. A chosen reaction nearly doubles
                // it at cold start, while a highlight adds four times that lift.
                if (key in trusted) max(.008, learned) else learned
            }
            .filterValues { it > 0 }
    val top = affinity.filterKeys { it !in trusted }.values.maxOrNull() ?: 0.0
    val byTarget = mutableMapOf<String, MutableList<Pair<String, Double>>>()
    affinity.forEach { (person, agreement) ->
        public.getValue(person).forEach { (id, weight) ->
            byTarget
                .getOrPut(id) { mutableListOf() }
                .add(person to agreement * weight * (if (person in feedback.curators) .15 else 1.0))
        }
    }
    val eligible =
        candidates
            .distinctBy { it.id }
            .filter {
                !feedback.excluded(it) &&
                    it.id !in known &&
                    it.time <= now &&
                    (it.author in follows || it.id in byTarget)
            }
    // Equal timestamps share the same recency rank. This is independent of the final score.
    val rank = mutableMapOf<Long, Int>()
    if (alphaTesting)
        eligible
            .sortedByDescending { it.time }
            .forEachIndexed { i, item -> rank.putIfAbsent(item.time, i + 1) }
    val ranked = eligible.map { note ->
        val voters = byTarget[note.id].orEmpty()
        val moderate = voters.filter {
            it.first !in trusted && top > 0 && affinity.getValue(it.first) / top in 0.2..0.4
        }
        val window = moderate.isNotEmpty()
        val evidence = interest.evidence(note)
        val best = (if (window) moderate else voters).maxByOrNull { it.second }?.first
        val why = buildList {
            if (note.author in follows) {
                val route = sources.describe(note.author)
                add(if (route.isBlank()) "You follow this author." else "Author source · $route")
            }
            if (window) add("Window pick from a curator with partial overlap.")
            if (best != null) {
                val action =
                    when (public.getValue(best)[note.id]) {
                        4 -> "highlighted"
                        3 -> "saved"
                        2 -> "reposted"
                        else -> "reacted to"
                    }
                val curator = names[best] ?: "Curator " + best.take(8)
                add(
                    if (best in trusted) "$curator, a curator you chose, $action this."
                    else "$curator $action this."
                )
                val via = sources.describe(best)
                if (via.isNotBlank()) add("Curator source · $via")
            }
            val age = (now - note.time) / 60
            val elapsed =
                when {
                    age < 1 -> "under a minute"
                    age < 60 -> "$age min"
                    age < 1440 -> "${age/60} h ${age%60} min"
                    else -> "${age/1440} d ${age%1440/60} h"
                }
            add(
                "Published $elapsed before selection." +
                    if (alphaTesting)
                        " By recency, #${rank.getValue(note.time)} of ${eligible.size} eligible posts."
                    else ""
            )
            addAll(evidence.reasons)
            if (best == null && evidence.reasons.isEmpty())
                add("Selected by recency without a personal boost.")
        }
            .joinToString("\n")
        val score = 0.01 + voters.sumOf { it.second }
        val decay = 1.0 / (1.0 + (now - note.time) / 86400.0)
        Scored(
            Card(note.id, why, window, curator = best),
            note,
            score * decay * evidence.multiplier * feedback.factor(note),
        )
    }
    val quota =
        ((size * .15).roundToInt() - carry.count { it.window }).coerceIn(0, size - carry.size)
    val carried = carry.mapNotNull { card -> candidates.find { it.id == card.id } }
    val picks = varied(ranked.filter { it.card.window }, quota, carried)
    val window = picks.map { it.card }
    val result =
        varied(
                ranked.filterNot { it.card.window },
                size - carry.size - window.size,
                carried + picks.map { it.candidate },
            )
            .map { it.card }
            .toMutableList()
    window.forEachIndexed { i, card ->
        result.add(
            ((i + 1) * (result.size + 1) / (window.size + 1)).coerceAtMost(result.size),
            card,
        )
    }
    return carry + result
}
