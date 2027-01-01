package app.hearth.domain

import kotlin.math.ln

/**
 * How well a text matches a word of a search, by the scoring known as BM25: the one sum behind choosing the
 * passages of a long file ([PassageFinder]) and ranking chats in a search ([ChatSearchIndex]).
 *
 * A word counts for more the rarer it is among the texts searched, and a text that says it often for more than
 * one that says it once, though less with each time, with long texts given no advantage for their length.
 */
internal object WordRanking {
    /** How much a word said again and again in a text goes on adding to its score. */
    const val SATURATION = 1.2

    /** How far a text's score is evened out for its length. */
    const val LENGTH_WEIGHT = 0.75

    /** How much a word tells the texts apart: the more of the [total] texts hold it, the less. */
    fun rarity(holders: Int, total: Int): Double {
        val held = holders.toDouble()
        return ln(1 + (total.toDouble() - held + 0.5) / (held + 0.5))
    }

    /**
     * What one word adds to the score of one text: [count] is how often the text says the word, [length] how many
     * words the text holds, [averageLength] how many the texts hold on average, and [rarity] what [rarity] gave.
     */
    fun score(count: Int, length: Int, averageLength: Double, rarity: Double): Double {
        val said = count.toDouble()
        val evened = said + SATURATION * (1 - LENGTH_WEIGHT + LENGTH_WEIGHT * length.toDouble() / averageLength)
        return rarity * said * (SATURATION + 1) / evened
    }
}
