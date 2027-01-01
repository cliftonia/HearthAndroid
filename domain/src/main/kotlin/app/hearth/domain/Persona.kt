package app.hearth.domain

import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable

/** Tells one persona from another. */
@Serializable
@JvmInline
value class PersonaId(val raw: String) {
    companion object {
        /** An identifier no other persona has. */
        fun new(): PersonaId = PersonaId(UUID.randomUUID().toString())
    }
}

/**
 * A set-up the user saves to give a chat in one tap: a role for the model to take on, and, if they like, the model and
 * the effort that suit it. Kept on this device only; it is never synced as a list. A chat that uses one keeps its own
 * copy of the role ([ChatPersona]).
 */
@Serializable
data class Persona(
    override val id: PersonaId = PersonaId.new(),
    override val name: String,
    /** The role, as the model is told it in every chat that uses the persona. */
    val instructions: String,
    /**
     * The model a chat is switched to when the persona is chosen; `null` for no preference. Kept by its identifier,
     * so that a model the server no longer offers simply counts as no preference.
     */
    val modelId: ModelId? = null,
    /** How hard the model is to think in a chat that uses the persona; `null` for no preference. */
    val thinkingLevel: ThinkingLevel? = null,
    override val updatedAt: Long = System.currentTimeMillis(),
) : NamedItem<PersonaId> {
    /** The role as a chat keeps it. */
    val snapshot: ChatPersona get() = ChatPersona(name, instructions)

    /** The first line of the instructions, for a row that has room for one. */
    val firstLine: String get() = instructions.firstLine
}

/** What the user wrote for a persona, before the rules have looked at it. */
data class PersonaDraft(
    val name: String,
    val instructions: String,
    val modelId: ModelId? = null,
    val thinkingLevel: ThinkingLevel? = null,
)

/** The limits on personas. */
object PersonaRules {
    /** The most personas kept at once. */
    const val MAXIMUM_COUNT = 50

    /** The most characters a persona's name may hold. */
    const val MAXIMUM_NAME_LENGTH = SavedName.MAXIMUM_LENGTH

    /** The most characters a persona's instructions may hold. */
    const val MAXIMUM_INSTRUCTIONS_LENGTH = 4_000

    val rules = SavedItemRules(MAXIMUM_COUNT, MAXIMUM_INSTRUCTIONS_LENGTH)
}

/** The personas, newest first, shared by the chat and the settings. */
typealias PersonaStore = SavedListStore<PersonaId, Persona>

/** How the domain reads and writes the personas. */
typealias PersonaDataProvider = ListDataProvider<Persona>

/** The store of personas over the given provider. */
fun personaStore(provider: PersonaDataProvider, now: () -> Long = System::currentTimeMillis): PersonaStore =
    SavedListStore(provider, PersonaRules.rules, now)

/** Personas kept as one JSON file, on the device only. */
fun ListDataProvider.Companion.personas(directory: File): PersonaDataProvider =
    jsonFile(File(directory, "Personas"), "personas.json", Persona.serializer())

/**
 * Adds a persona, or changes the one with the given identifier. A chat that already uses the persona keeps the copy
 * it took.
 */
suspend fun PersonaStore.save(draft: PersonaDraft, id: PersonaId? = null): SavedItemOutcome<Persona> =
    save(SavedItemEntry(draft.name, draft.instructions, id)) { kept, name, instructions, now ->
        Persona(kept ?: PersonaId.new(), name, instructions, draft.modelId, draft.thinkingLevel, now)
    }
