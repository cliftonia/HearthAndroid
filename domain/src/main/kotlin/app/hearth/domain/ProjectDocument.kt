package app.hearth.domain

import kotlinx.serialization.Serializable

/**
 * What a project keeps of one of its reference files: its name and how much is in it. The text itself is kept in a
 * file of its own ([ProjectDocumentProvider]) and read only when a chat needs it, so that a library of books does not
 * have to be read every time the app starts. These figures are this device's own: what is synced is the text.
 */
@Serializable
data class ProjectDocument(
    val id: String,
    val name: String = "",
    /** How long the text is, in characters as the prompt's allowance counts them. */
    val characterCount: Int = 0,
    val wordCount: Int = 0,
    /** How many pages the text is divided into; `null` for a file without pages. */
    val pageCount: Int? = null,
    /** What the text comes to ([MeaningIndex.fingerprint]), which tells whether the passages read from it are still its own. */
    val fingerprint: Long = 0,
) {
    companion object {
        /** The record of a file, measured from its text. */
        fun describing(document: AttachedDocument): ProjectDocument = ProjectDocument(
            id = document.id,
            name = document.name,
            characterCount = document.text.length,
            wordCount = wordCount(document.text),
            pageCount = DocumentPages.pageCount(document.text),
            fingerprint = MeaningIndex.fingerprint(document.text),
        )

        /** How many runs of anything but white space a text holds. */
        private fun wordCount(text: String): Int {
            var count = 0
            var isInWord = false
            for (character in text) {
                val isSpace = character.isWhitespace()
                if (!isSpace && !isInWord) count += 1
                isInWord = !isSpace
            }
            return count
        }
    }
}

/** One passage of a reference file, as it is found for a question and quoted to the model. */
data class DocumentPassage(
    val documentId: String,
    /** The file's name. */
    val name: String,
    /** Where the passage stands among the file's passages, counting from one. */
    val ordinal: Int,
    /** The page the passage begins on, counting from one; `null` for a file without pages. */
    val page: Int?,
    val text: String,
) {
    companion object {
        /**
         * Every passage of a file, in order. The cutting is [PassageFinder]'s, so that a passage found by its meaning
         * is the very one the search by words would weigh.
         */
        fun all(document: AttachedDocument): List<DocumentPassage> {
            val parts = PassageFinder().passages(document.text)
            val pages = DocumentPages.pages(parts)
            return parts.mapIndexed { index, part -> DocumentPassage(document.id, document.name, index + 1, pages[index], part) }
        }
    }
}

/** What a chat is given of its project's reference files for one turn. */
sealed interface ProjectFiles {
    /** Nothing: the project has no files, or none could be read. */
    data object Nothing : ProjectFiles

    /**
     * The files' whole texts, of which the prompt quotes what its allowance holds, chosen by the words they share with
     * the question when they are too long for it.
     */
    data class Texts(val files: List<AttachedDocument>) : ProjectFiles

    /** The passages nearest in meaning to the question, nearest first, which the prompt numbers for citing. */
    data class Passages(val passages: List<DocumentPassage>) : ProjectFiles
}

/** A passage of a reference file that a reply cited, kept with the reply so that it can be shown under it. */
@Serializable
data class DocumentSource(
    /** The number the reply cites it by, as `[3]`. */
    val number: Int,
    val documentId: String,
    /** The file's name as it was when the reply was written. */
    val name: String = "",
    /** The page the passage begins on, counting from one; `null` for a file without pages. */
    val page: Int? = null,
    /** Where the passage stands among the file's passages, counting from one. */
    val ordinal: Int,
    /** The passage's first words, on one line: shown when the file itself has since gone. */
    val excerpt: String = "",
) {
    /**
     * The passage itself, whole, cut from its file's text as the file stands now; `null` when the file no longer has a
     * passage at that place that begins as this one did, as after it was replaced by another of its name.
     */
    fun passage(text: String): String? {
        val part = PassageFinder().passages(text).getOrNull(ordinal - 1) ?: return null
        return if (part.collapsingWhitespace.startsWith(excerpt)) part.trim() else null
    }

    companion object {
        /** The most characters kept of the passage. */
        const val EXCERPT_LENGTH = 200

        /** The source a passage becomes once a reply has cited it by the given number. */
        fun citing(number: Int, passage: DocumentPassage): DocumentSource = DocumentSource(
            number = number,
            documentId = passage.documentId.lowercase(),
            name = passage.name,
            page = passage.page,
            ordinal = passage.ordinal,
            excerpt = passage.text.collapsingWhitespace.firstCodePoints(EXCERPT_LENGTH),
        )
    }
}
