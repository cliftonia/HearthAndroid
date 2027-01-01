package app.hearth.domain

import java.util.Locale

/**
 * Which models the index of meanings may be made with: only those the user's own chat server runs itself, since
 * making it sends the words of every chat to the model.
 */
object EmbeddingModelRule {
    /** What the server calls the ability to make vectors of texts. */
    private const val CAPABILITY = "embedding"

    /** What the name of a model made for it holds, where the server does not say what a model can do. */
    private const val NAME_MARK = "embed"

    /** How the server ends the name of a model it passes on to a remote host. */
    private val cloudSuffixes = listOf(":cloud", "-cloud")

    /** What is put before a text for a model that was taught to be told what the text is for. */
    data class TaskPrefixes(
        /** Put before what is searched for. */
        val query: String,
        /** Put before a message that is read into the index. */
        val document: String,
    )

    /** The models known to want a prefix, by how their names begin, as their makers document them. */
    private val knownPrefixes = listOf(
        "nomic-embed-text" to TaskPrefixes(query = "search_query: ", document = "search_document: "),
        "mxbai-embed-large" to TaskPrefixes(query = "Represent this sentence for searching relevant passages: ", document = ""),
    )

    /** What is put before the texts sent to the model of this name; nothing for a model that is not known. */
    fun prefixes(name: String): TaskPrefixes {
        val lowered = lowered(name)
        return knownPrefixes.firstOrNull { (nameStart, _) -> lowered.startsWith(nameStart) }?.second ?: TaskPrefixes(query = "", document = "")
    }

    /**
     * Whether a model the server lists is one to offer: it says it makes vectors, or is named for it, and the server
     * runs it itself.
     *
     * @param isPassedOn Whether the server passes the model's work on to a remote host.
     */
    fun offers(name: String, capabilities: List<String>?, isPassedOn: Boolean): Boolean {
        val makesVectors = capabilities?.contains(CAPABILITY) == true || name.lowercase(Locale.ROOT).contains(NAME_MARK)
        return makesVectors && !isPassedOn && allows(name)
    }

    /**
     * Whether texts may be sent to the model of this name: never to one the server passes on to a remote host, and
     * never to a cloud provider's.
     */
    fun allows(name: String): Boolean {
        val lowered = lowered(name)
        return lowered.isNotEmpty() && cloudSuffixes.none { lowered.endsWith(it) } && ModelAddress.of(ModelId(name)).source == ModelAddress.Source.Server
    }

    /** The name as it is compared: without the spaces around it, in small letters. */
    private fun lowered(name: String): String = name.trim().lowercase(Locale.ROOT)
}
