package app.hearth.domain

import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable

/** Tells one saved prompt from another. */
@Serializable
@JvmInline
value class PromptId(val raw: String) {
    companion object {
        /** An identifier no other prompt has. */
        fun new(): PromptId = PromptId(UUID.randomUUID().toString())
    }
}

/**
 * A message the user writes often, kept under a short name so that it can be called up in the composer by typing a
 * slash. Kept on this device only; it is never synced.
 */
@Serializable
data class SavedPrompt(
    override val id: PromptId = PromptId.new(),
    override val name: String,
    /** What is put in the composer when the prompt is chosen. */
    val text: String,
    override val updatedAt: Long = System.currentTimeMillis(),
) : NamedItem<PromptId> {
    /** The first line of the text, for a row that has room for one. */
    val firstLine: String get() = text.firstLine
}

/** The limits on saved prompts. */
object PromptRules {
    /** The most prompts kept at once. */
    const val MAXIMUM_COUNT = 100

    /** The most characters a prompt's name may hold. */
    const val MAXIMUM_NAME_LENGTH = SavedName.MAXIMUM_LENGTH

    /** The most characters a prompt's text may hold. */
    const val MAXIMUM_TEXT_LENGTH = 4_000

    val rules = SavedItemRules(MAXIMUM_COUNT, MAXIMUM_TEXT_LENGTH)
}

/** The saved prompts, newest first, shared by the composer and the settings. */
typealias PromptStore = SavedListStore<PromptId, SavedPrompt>

/** How the domain reads and writes the saved prompts. */
typealias PromptDataProvider = ListDataProvider<SavedPrompt>

/** The store of saved prompts over the given provider. */
fun promptStore(provider: PromptDataProvider, now: () -> Long = System::currentTimeMillis): PromptStore =
    SavedListStore(provider, PromptRules.rules, now)

/** Prompts kept as one JSON file, on the device only. */
fun ListDataProvider.Companion.prompts(directory: File): PromptDataProvider =
    jsonFile(File(directory, "Prompts"), "prompts.json", SavedPrompt.serializer())

/** Adds a prompt, or changes the one with the given identifier. */
suspend fun PromptStore.save(name: String, text: String, id: PromptId? = null): SavedItemOutcome<SavedPrompt> =
    save(SavedItemEntry(name, text, id)) { kept, keptName, keptText, now -> SavedPrompt(kept ?: PromptId.new(), keptName, keptText, now) }
