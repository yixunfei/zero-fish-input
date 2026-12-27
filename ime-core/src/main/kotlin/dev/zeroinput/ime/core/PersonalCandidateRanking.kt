package dev.zeroinput.ime.core

import dev.zeroinput.engine.api.Candidate
import kotlin.math.ln

/** Engine scores use incompatible units; use stable rank priors and a bounded personal bonus. */
internal object PersonalCandidateRanking {
    fun merge(native: List<Candidate>, personal: List<Candidate>, input: String, threshold: Int,
        frequencies: Map<String, Int> = emptyMap(),
        exactIds: Set<String> = personal.filter { it.input == input }.mapTo(HashSet(), Candidate::id)): List<Candidate> {
        val learned = personal.groupBy(Candidate::text).mapValues { (_, rows) ->
            rows.maxWith(compareBy<Candidate> { it.id in exactIds }.thenBy { it.score })
        }
        val nativeRanks = buildMap { native.forEachIndexed { index, candidate -> putIfAbsent(candidate.text, index) } }
        val hasExactPinyin = native.any { it.pinyinMatch?.exact == true }
        // A text match deduplicates the row, not its selection ownership. Keep the
        // engine identity so selection retains the reading and native editing route.
        val distinctNative = native.distinctBy(Candidate::id)
        return (distinctNative + personal.filter { it.text !in nativeRanks }.distinctBy(Candidate::text))
            .sortedWith(compareByDescending<Candidate> { candidate ->
                hasExactPinyin && (candidate.pinyinMatch?.exact == true ||
                    candidate.text !in nativeRanks && candidate.id in exactIds)
            }.thenByDescending { candidate ->
                val prior = nativeRanks[candidate.text]?.let { 1.0 / (it + 1) } ?: 0.0
                val learnedCandidate = learned[candidate.text]
                // A native match already validates the spelling. Reuse the word's existing
                // frequency across full/abbreviated input without inventing a personal route.
                val wordCount = if (candidate.text in nativeRanks) frequencies[candidate.text] ?: 0 else 0
                val count = maxOf(learnedCandidate?.score ?: 0, wordCount)
                val bonus = if (count < threshold) 0.0 else {
                    val match = if (wordCount >= threshold || learnedCandidate?.id in exactIds) 1.0 else 0.55
                    match * (1.1 + ln(count.coerceAtMost(1_000_000).toDouble() / threshold))
                }
                prior + bonus
            })
    }
}
