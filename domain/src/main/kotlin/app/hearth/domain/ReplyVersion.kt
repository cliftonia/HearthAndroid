package app.hearth.domain

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** One attempt at a reply. Asking again keeps the earlier attempts, so they can be looked back at. */
// Leaving a value out of what is written when it is the default (`EncodeDefault`) is still marked experimental by the library.
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ReplyVersion(
    val text: String,
    val thinking: String = "",
    val thinkingSeconds: Int? = null,
    val sources: List<SearchSource> = emptyList(),
    /** The model that wrote the attempt; `null` for one saved before that was kept. */
    val modelId: ModelId? = null,
    /** How fast and how long the attempt was; `null` where the server reported nothing, or the attempt was cut short. */
    val statistics: ReplyStatistics? = null,
    /** The passages of the project's reference files the attempt cited; left out of what is written when there are none. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val documentSources: List<DocumentSource> = emptyList(),
)

/** How many attempts at this reply there are, the shown one included. */
val Message.versionCount: Int get() = otherVersions.size + 1

/** Where the shown attempt stands among them all, counting from zero. A saved place that cannot be is brought within them. */
val Message.shownVersionIndex: Int get() = versionIndex.coerceIn(0, otherVersions.size)

/** Every attempt in the order it was made, the shown one in its place. */
val Message.allVersions: List<ReplyVersion>
    get() {
        val shown = ReplyVersion(text, thinking, thinkingSeconds, sources, modelId, statistics, documentSources)
        return otherVersions.toMutableList().apply { add(shownVersionIndex, shown) }
    }

/**
 * An empty reply to be filled by asking again, or by asking another model, with this reply and its other attempts
 * kept behind it. It is a new message that stands for the same reply, so it takes this one's bookmark with it.
 * [writtenBy] is the model that is asked, which the new attempt is remembered as written by.
 */
fun Message.startingNewVersion(now: Long = System.currentTimeMillis(), writtenBy: ModelId? = null): Message {
    val kept = if (text.isEmpty() && thinking.isEmpty()) otherVersions else allVersions
    return Message(
        role = role,
        text = "",
        otherVersions = kept,
        versionIndex = kept.size,
        isResearch = isResearch,
        createdAt = now,
        modelId = writtenBy,
        bookmarkedAt = bookmarkedAt,
    )
}

/** The same reply with the figures of its shown attempt, kept once the attempt has finished. */
fun Message.keeping(statistics: ReplyStatistics): Message = copy(statistics = statistics)

/** The same reply showing another of its attempts. A place outside the attempts changes nothing. */
fun Message.showingVersion(index: Int): Message {
    val versions = allVersions
    if (index !in versions.indices || index == shownVersionIndex) return this
    return showing(versions[index], index, versions.filterIndexed { place, _ -> place != index })
}

/**
 * The reply without the attempt that is shown, showing the latest of the others instead; `null` if there are none.
 * It is what is left when asking again came to nothing.
 */
fun Message.droppingShownVersion(): Message? {
    val latest = otherVersions.lastOrNull() ?: return null
    return showing(latest, otherVersions.size - 1, otherVersions.dropLast(1))
}

private fun Message.showing(version: ReplyVersion, index: Int, others: List<ReplyVersion>): Message = copy(
    text = version.text,
    thinking = version.thinking,
    thinkingSeconds = version.thinkingSeconds,
    sources = version.sources,
    documentSources = version.documentSources,
    modelId = version.modelId,
    statistics = version.statistics,
    otherVersions = others,
    versionIndex = index,
)
