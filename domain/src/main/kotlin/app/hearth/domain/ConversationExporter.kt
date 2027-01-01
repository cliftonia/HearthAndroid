package app.hearth.domain

/** Writes a conversation out as Markdown, ready to share. */
class ConversationExporter(
    /** The heading over each of the user's messages. */
    private val userLabel: String,
    /** The heading over each reply. */
    private val assistantLabel: String,
    /** The title used when the conversation has none. */
    private val untitled: String,
    /** The words a reply's cited passages of reference files are listed with. */
    private val files: DocumentSourceWording = DocumentSourceWording.plain,
) {
    /**
     * A title, then each message under the name of who wrote it, with a reply's sources listed beneath it, and
     * beneath those the passages of reference files it cited.
     */
    fun markdown(conversation: Conversation): String {
        val title = "# " + conversation.title.ifEmpty { untitled }
        val turns = conversation.messages.filterNot { it.isEmpty }.map { message ->
            val label = if (message.role == MessageRole.USER) userLabel else assistantLabel
            listOf("**$label**", message.text, sources(message), fileSources(message)).filter { it.isNotEmpty() }.joinToString("\n\n")
        }
        return (listOf(title) + turns).joinToString("\n\n") + "\n"
    }

    /**
     * A reply's web sources, numbered as the reply cites them. Beside cited passages of files they are listed without
     * numbers: the passages are numbered on from the web results the turn began with, which are not all of these, so
     * a number written here could be a passage's.
     */
    private fun sources(message: Message): String = message.sources.mapIndexed { index, source ->
        val mark = if (message.documentSources.isEmpty()) "${index + 1}." else "-"
        "$mark [${source.title}](${source.url})"
    }.joinToString("\n")

    /** The passages of reference files a reply cited, each under the number the reply cites it by. */
    private fun fileSources(message: Message): String {
        if (message.documentSources.isEmpty()) return ""
        return "${files.heading}:\n" + message.documentSources.joinToString("\n") { "- ${files.line(it)}" }
    }
}
