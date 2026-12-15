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
)

data class Card(
    val id: String,
    val why: String,
    val window: Boolean = false,
    val rolled: Boolean = false,
    val seen: Boolean = false,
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
): List<Card> {
    val carry = previous.filter { !it.seen && !it.rolled }.take(size).map { it.copy(rolled = true) }
    val known = previous.map { it.id }.toSet()
    val affinity = public.mapValues { overlap(mine, it.value) }.filterValues { it > 0 }
    val top = affinity.values.maxOrNull() ?: 0.0
    val ranked =
        candidates
            .distinctBy { it.id }
            .filter { it.id !in known && it.time <= now }
            .mapNotNull { note ->
                val voters = affinity.filterKeys { public[it]?.containsKey(note.id) == true }
                val moderate = voters.any { it.value / top in 0.2..0.4 }
                val direct = note.author in follows
                if (!direct && voters.isEmpty()) return@mapNotNull null
                val why =
                    if (voters.isEmpty()) "From your follows and packs"
                    else
                        "Chosen by ${voters.size} like-minded curator" +
                            if (voters.size == 1) "" else "s"
                val score =
                    voters.entries.sumOf { (key, value) ->
                        value * public.getValue(key).getValue(note.id)
                    }
                val decay = 1.0 / (1.0 + (now - note.time) / 86400.0)
                val rank =
                    (if (voters.isEmpty()) 0.01 else score) * decay * if (note.article) 1.5 else 1.0
                Card(note.id, why, moderate) to rank
            }
            .sortedByDescending { it.second }
            .map { it.first }
    val quota =
        ((size * .15).roundToInt() - carry.count { it.window }).coerceIn(0, size - carry.size)
    val window = ranked.filter { it.window }.take(quota)
    val result =
        ranked.filterNot { it.window }.take(size - carry.size - window.size).toMutableList()
    window.forEachIndexed { i, card ->
        result.add(
            ((i + 1) * (result.size + 1) / (window.size + 1)).coerceAtMost(result.size),
            card,
        )
    }
    return carry + result
}
