package org.diakrisis.app

import org.commonmark.node.Node

data class Passage(val start: Int, val end: Int, val text: String)

// CommonMark offsets and Compose selection indices both use UTF-16 code units.
// Decoration has no source range. A replaced mention maps to its complete original token.
class PassageMap(private val source: String) {
    private val runs = mutableListOf<Run>()

    private data class Run(
        val display: Int,
        val until: Int,
        val from: Int,
        val to: Int,
        val literal: Boolean,
    )

    fun add(node: Node, start: Int, rendered: String, format: (String) -> String) {
        val first = node.sourceSpans.firstOrNull() ?: return
        val from = first.inputIndex
        val last = node.sourceSpans.last()
        val to = (last.inputIndex + last.length).coerceAtMost(source.length)
        if (from >= to || rendered.isEmpty()) return
        val raw = source.substring(from, to)
        if (raw == rendered) {
            runs.add(Run(start, start + raw.length, from, to, true))
            return
        }
        val offset = raw.indexOf(rendered)
        if (offset >= 0) {
            runs.add(
                Run(
                    start,
                    start + rendered.length,
                    from + offset,
                    from + offset + rendered.length,
                    true,
                )
            )
            return
        }
        var input = 0
        var output = 0
        val pieces = mutableListOf<Run>()
        for (match in token.findAll(raw)) {
            val plain = match.range.first - input
            if (plain > 0)
                pieces.add(
                    Run(
                        start + output,
                        start + output + plain,
                        from + input,
                        from + input + plain,
                        true,
                    )
                )
            output += plain
            val replacement = format(match.value)
            input = match.range.last + 1
            pieces.add(
                Run(
                    start + output,
                    start + output + replacement.length,
                    from + match.range.first,
                    from + input,
                    false,
                )
            )
            output += replacement.length
        }
        if (
            pieces.isNotEmpty() &&
                format(raw) == rendered &&
                output + raw.length - input == rendered.length
        ) {
            runs.addAll(pieces)
            if (input < raw.length)
                runs.add(Run(start + output, start + rendered.length, from + input, to, true))
        } else {
            // Escapes and entities can collapse multiple Markdown characters into one glyph.
            var cursor = 0
            rendered.forEachIndexed { i, c ->
                if (cursor >= raw.length) return@forEachIndexed
                val end =
                    when {
                        raw[cursor] == '&' && raw.indexOf(';', cursor) in cursor + 2..cursor + 32 ->
                            raw.indexOf(';', cursor) + 1
                        raw[cursor] == '\\' && raw.getOrNull(cursor + 1) == c -> cursor + 2
                        else -> cursor + 1
                    }
                runs.add(Run(start + i, start + i + 1, from + cursor, from + end, false))
                cursor = end
            }
        }
    }

    fun select(start: Int, end: Int): Passage? {
        val a = runs.firstOrNull { it.until > start && it.display < end } ?: return null
        val b = runs.last { it.until > start && it.display < end }
        val from = a.from + if (a.literal) (start - a.display).coerceAtLeast(0) else 0
        val to = b.to - if (b.literal) (b.until - end).coerceAtLeast(0) else 0
        return if (from >= to) null else Passage(from, to, source.substring(from, to))
    }

    fun restore(action: LocalAction): IntRange? {
        val start = action.quoteStart ?: return null
        val end = action.quoteEnd ?: return null
        if (
            start < 0 ||
                end > source.length ||
                start >= end ||
                source.substring(start, end) != action.content
        )
            return null
        val a = runs.firstOrNull { it.to > start && it.from < end } ?: return null
        val b = runs.last { it.to > start && it.from < end }
        val from = a.display + if (a.literal) (start - a.from).coerceAtLeast(0) else 0
        val until = b.until - if (b.literal) (b.to - end).coerceAtLeast(0) else 0
        return from until until
    }
}
