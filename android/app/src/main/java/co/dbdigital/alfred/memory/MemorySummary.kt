package co.dbdigital.alfred.memory

import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.ui.memory.humaniseKey

/** The short "what you know about Dan" block that goes into the dynamic system prompt. */
object MemorySummary {
    const val HEADING = "What you know about Dan:"
    private const val MAX_VALUE = 200

    /**
     * Pinned live facts (newest first) as `Car reg: AB12 CDE` lines, then one `People:` line of
     * `Kate (sister)` entries for live people with a relationship. The whole text, heading
     * included, stays within [cap] characters: lines that don't fit are dropped whole.
     * Null when no line fits.
     */
    fun build(facts: List<FactEntity>, people: List<PersonEntity>, cap: Int = 1200): String? {
        val lines = ArrayList<String>()
        var length = HEADING.length

        fun tryAdd(line: String) {
            if (length + 1 + line.length <= cap) {
                lines += line
                length += 1 + line.length
            }
        }

        facts.filter { it.deletedAt == null && it.pinned }
            .sortedByDescending { it.updatedAt }
            .forEach { tryAdd("${humaniseKey(it.key)}: ${oneLine(it.value)}") }

        val entries = people.filter { it.deletedAt == null && !it.relationship.isNullOrBlank() }
            .sortedBy { it.name.lowercase() }
            .map { "${it.name.trim()} (${it.relationship!!.trim()})" }
        if (entries.isNotEmpty()) tryAdd("People: ${entries.joinToString(", ")}.")

        return if (lines.isEmpty()) null else (listOf(HEADING) + lines).joinToString("\n")
    }

    private fun oneLine(value: String): String {
        val flat = value.trim().replace(Regex("\\s+"), " ")
        return if (flat.length <= MAX_VALUE) flat else flat.take(MAX_VALUE - 1).trimEnd() + "…"
    }
}
