package app.hearth.domain

/** The words a shared chat lists a reply's cited passages with. */
class DocumentSourceWording(
    /** The heading over them. */
    val heading: String,
    /** Where in its file a passage is, as "p. 12" or "passage 3". */
    val place: (DocumentSource) -> String,
) {
    /** One cited passage on a line: its number, its file's name and where in the file it is. */
    fun line(source: DocumentSource): String = "[${source.number}] ${source.name.singleLine}, ${place(source)}"

    companion object {
        /** Plain English, for where no words are given, as in a test. The app gives its own. */
        val plain = DocumentSourceWording("From your files") { source -> source.page?.let { "p. $it" } ?: "passage ${source.ordinal}" }
    }
}

/**
 * Tells which of the passages a turn was given its reply cited, so that they can be kept with the reply and shown
 * under it.
 *
 * The passages found for a question are numbered in the prompt, on from any web results given above them, and the
 * model is asked to mark what it takes from one as `[n]`. Once the reply is written, every number in it that is a
 * passage's becomes a source; passages the reply did not cite are dropped, and so are numbers nothing stands behind.
 */
object DocumentCitations {
    /**
     * The passages a reply cited, in the order of their numbers.
     *
     * @param text The reply as the model wrote it.
     * @param passages The passages the turn was given, in the order they were numbered.
     * @param firstNumber The number the first of them was given.
     */
    fun sources(text: String, passages: List<DocumentPassage>, firstNumber: Int): List<DocumentSource> {
        if (passages.isEmpty()) return emptyList()
        return ResearchCitationTransformer().citedNumbers(text).sorted().mapNotNull { number ->
            passages.getOrNull(number - firstNumber)?.let { DocumentSource.citing(number, it) }
        }
    }
}
