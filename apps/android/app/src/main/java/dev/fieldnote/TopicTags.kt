package dev.fieldnote

import java.util.Locale

/** Short phrases from the transcript, ranked by similarity to its passages. */
class TopicTags(private val encoder: Encoder) {
    private val words = Regex("""[\p{L}][\p{L}\p{M}'’-]*""")
    private val ignored = """
        a about after again all also am an and another any are around as at back be because been before
        being between but by can cannot come could day did do does doing don't down each even every
        few first for from get gets getting go going gonna got had has have having he her here him his
        how i i'd i'll i'm i've if in into is it it's its just kind know like make makes making many may
        me might more most much my need next no not now of off oh on once one only or other our out
        over really said same say says see she should so some something sort still such than that that's
        the their them then there there's these they thing things think thinking this those thought
        through to today together tomorrow too try uh um up us use using very want was way we well were
        what when where which while who why will with would yeah yes yesterday you your
    """.trimIndent().split(Regex("\\s+")).toSet()

    fun select(text: String, passages: List<Passage>): List<String> {
        val candidates = linkedMapOf<String, Int>()
        val names = linkedSetOf<String>()
        var previous: MatchResult? = null
        for (word in words.findAll(text)) {
            val term = word.value.trimEnd('-', '\'', '’').lowercase(Locale.ROOT)
            if (term.length < 3 || term in ignored) { previous = null; continue }
            candidates[term] = (candidates[term] ?: 0) + 1
            if (word.range.first > 0 && word.value.first().isUpperCase()) names += term
            previous?.let { prior ->
                if (text.substring(prior.range.last + 1, word.range.first).isBlank()) {
                    val pair = prior.value.lowercase(Locale.ROOT) + " " + term
                    candidates[pair] = (candidates[pair] ?: 0) + 1
                }
            }
            previous = word
        }
        val shortlist = candidates.keys.sortedByDescending {
            candidates.getValue(it) + if (it in names) 2 else 0
        }.take(18)
        val ranked = shortlist.sortedByDescending { term ->
            val vector = encoder.embed(term)
            passages.maxOf { similarity(it.vector, vector) } + if (term in names) .12f else 0f
        }
        val selected = mutableListOf<String>()
        val used = mutableSetOf<String>()
        for (term in ranked) {
            val tokens = term.split(' ')
            if (tokens.any { it in used }) continue
            selected += term.replaceFirstChar { it.titlecase(Locale.ROOT) }
            used.addAll(tokens)
            if (selected.size == 2) break
        }
        return selected
    }
}
