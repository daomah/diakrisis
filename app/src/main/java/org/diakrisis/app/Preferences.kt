package org.diakrisis.app

// Negative kinds are local-only preferences. They are never Nostr events.
const val TRUST = -1
const val LESS = -2

fun List<LocalAction>.trusted() = filter { it.kind == TRUST }.map { it.target }.toSet()

fun trust(key: String, label: String) = LocalAction(TRUST, "[]", label, key, localId = "trust:$key")

enum class Reason(val label: String) {
    Format("Posts like this"),
    Topic("This topic"),
    Author("This author"),
    Curator("This curator"),
    Seen("I’ve seen this already"),
}

fun less(id: String, reason: Reason, value: String) =
    LocalAction(LESS, "[]", value, id, source = reason.name, localId = "less:$id")

private val digits = Regex("""\d+""")
private val symbols = Regex("""[\p{So}\p{Sk}\uFE0F]+""")
private val spaces = Regex("""\s+""")

// Require a stable verbal anchor plus a grid or multiple changing numbers.
fun templateShape(text: String): String? {
    if (text.length !in 5..480) return null
    val line = text.trim().lineSequence().first().lowercase()
    val grid = text.count { it.category == CharCategory.OTHER_SYMBOL || it.isHighSurrogate() } >= 5
    if (!grid && digits.findAll(line).take(2).count() < 2) return null
    val anchor = spaces.replace(symbols.replace(digits.replace(line, "#"), " "), " ").trim()
    return anchor.takeIf { it.length <= 85 && it.count(Char::isLetter) >= 3 }
}

fun Candidate.similar(other: Candidate): Boolean =
    (shape != null && shape == other.shape) ||
        (text.isNotBlank() && text.trim().equals(other.text.trim(), true)) ||
        (terms.size >= 6 &&
            other.terms.size >= 6 &&
            terms.count { it in other.terms } >= .8 * maxOf(terms.size, other.terms.size))

class Feedback(actions: List<LocalAction>, documents: List<Candidate>) {
    private val groups = actions.filter { it.kind == LESS }.groupBy { it.source }

    private fun values(reason: Reason) = groups[reason.name].orEmpty().map { it.content }.toSet()

    val authors = values(Reason.Author)
    val curators = values(Reason.Curator)
    val topics = values(Reason.Topic)
    private val seen = groups[Reason.Seen.name].orEmpty().map { it.target }.toSet()
    private val copies =
        documents
            .filter { it.id in seen && it.text.isNotBlank() }
            .map { it.text.trim().lowercase() }
            .toSet()
    private val formats = groups[Reason.Format.name].orEmpty().map { it.target }.toSet()
    private val examples = documents.filter { it.id in formats }

    fun excluded(item: Candidate) =
        item.id in seen || (copies.isNotEmpty() && item.text.trim().lowercase() in copies)

    fun factor(item: Candidate): Double {
        val matches = examples.any { example ->
            example.similar(item) ||
                (example.shape == null &&
                    example.terms.size >= 2 &&
                    example.terms.count { it in item.terms } >= maxOf(2, example.terms.size / 2))
        }
        return (if (item.author in authors) .2 else 1.0) *
            (if (topics.any { it in item.terms }) .25 else 1.0) *
            (if (matches) .1 else 1.0)
    }
}
