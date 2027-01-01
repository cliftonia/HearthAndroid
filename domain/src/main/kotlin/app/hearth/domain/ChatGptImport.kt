package app.hearth.domain

import app.hearth.data.ChatGptConversationDto
import app.hearth.data.ChatGptMessageDto
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * Turns the `conversations.json` of a ChatGPT data export into Hearth chats.
 *
 * Of each chat only the path that was last shown is taken, and of that only what the user and the assistant wrote as
 * text: instructions, tool calls, code runs, reasoning and hidden messages are passed over, and pictures and files
 * are not brought in. Everything read is kept as plain text and is never acted on. A chat is given an identifier
 * worked out from its identifier in the export, so the same file read twice makes the same chats, on any device.
 *
 * @param pictureLabel What stands for a message of the user's that held only pictures, so that the reply to it
 *   still makes sense.
 */
class ChatGptImport(private val pictureLabel: String) {
    /** What a file held. */
    data class Result(
        /** The chats to add, in the file's order. None of them is already held. */
        val conversations: List<Conversation>,
        /** How many chats of the file are already held, and were left as they are. */
        val alreadyHereCount: Int,
        /** How many entries were not chats that could be read, or held nothing the user wrote. */
        val unreadableCount: Int,
        /**
         * Whether the file held more new chats than were taken, by their number ([MAXIMUM_CONVERSATIONS]) or by how
         * much they say, so that some were left for another time.
         */
        val isCapped: Boolean,
    )

    /**
     * Reads a file's entries, one at a time as [entries] gives them: `null` for one that is not a chat.
     *
     * @param held The chats already on the device, which are counted and never replaced.
     * @param now The time given to a chat that tells none of its own.
     * @param maximumCharacters How much text is taken at once, counted in the characters of the messages kept. Once
     *   the chats taken hold that much, the next new chat ends the reading and the rest are left for another time,
     *   so that what is read always fits in memory. At least one new chat is always taken.
     * @throws ChatImportError with [ChatImportErrorKind.NOT_AN_EXPORT] when the file holds nothing that is a chat.
     */
    fun result(
        entries: Sequence<ChatGptConversationDto?>,
        held: Set<ConversationId> = emptySet(),
        now: Long,
        maximumCharacters: Long = Long.MAX_VALUE,
    ): Result {
        val conversations = mutableListOf<Conversation>()
        var characterCount = 0L
        val seen = held.toMutableSet()
        var chatCount = 0
        var alreadyHereCount = 0
        var unreadableCount = 0
        var isCapped = false
        for (dto in entries) {
            if (dto == null) {
                unreadableCount += 1
                continue
            }
            chatCount += 1
            val id = conversationId(dto)
            if (id in seen) {
                alreadyHereCount += 1
                continue
            }
            val conversation = conversation(dto, id, now)
            if (conversation == null) {
                unreadableCount += 1
                continue
            }
            if (conversations.size >= MAXIMUM_CONVERSATIONS || characterCount >= maximumCharacters) {
                isCapped = true
                break
            }
            seen += id
            conversations += conversation
            characterCount += conversation.messages.sumOf { it.text.length.toLong() }
        }
        if (chatCount == 0) throw ChatImportError(ChatImportErrorKind.NOT_AN_EXPORT)
        return Result(conversations, alreadyHereCount, unreadableCount, isCapped)
    }

    // One chat

    /**
     * The chat as Hearth keeps it; `null` when nothing the user wrote is left of it. It is not private, in no
     * project, and has no model of its own, so it carries on with whichever model is chosen; it is marked as
     * imported, since nothing in it was typed here.
     */
    private fun conversation(dto: ChatGptConversationDto, id: ConversationId, now: Long): Conversation? {
        val created = dto.createTime?.let(::milliseconds)
        val messages = messages(dto, start = created ?: now)
        val firstAsked = messages.firstOrNull { it.role == MessageRole.USER } ?: return null
        val createdAt = created ?: messages.first().createdAt
        val updatedAt = dto.updateTime?.let(::milliseconds) ?: messages.last().createdAt
        return Conversation(
            id = id,
            title = renamedTitle(dto.title.orEmpty()) ?: provisionalTitle(firstAsked.text),
            messages = messages,
            isImported = true,
            createdAt = createdAt,
            updatedAt = max(updatedAt, createdAt),
        )
    }

    /**
     * What the user and the assistant wrote along the path that was shown, as messages.
     *
     * @param start The time given to a message that tells none of its own, with none before it that does.
     */
    private fun messages(dto: ChatGptConversationDto, start: Long): List<Message> {
        val source = sourceId(dto)
        val messages = mutableListOf<Message>()
        for (nodeId in shownPath(dto)) {
            val node = dto.mapping[nodeId]?.message ?: continue
            val role = ROLES[node.role] ?: continue
            val text = text(node, role) ?: continue
            val last = messages.lastOrNull()
            if (last?.role == role) {
                // Several messages in a row from one side, as when a reply came in pieces around a tool call, are one.
                messages[messages.lastIndex] = last.copy(text = (last.text + "\n\n" + text).clipped(MAXIMUM_MESSAGE_LENGTH))
            } else {
                // A message that tells no time of its own is taken to follow straight on from the one before it.
                val createdAt = node.createTime?.let(::milliseconds) ?: last?.createdAt ?: start
                messages += Message(id = MessageId(uuid("$source/$nodeId")), role = role, text = text, createdAt = createdAt)
            }
        }
        return messages
    }

    /**
     * The text of a message that is to be kept; `null` for one that is hidden, is not text, is empty, or is a call
     * the assistant made to a tool, which an export writes as text addressed to the tool and not to everyone.
     */
    private fun text(message: ChatGptMessageDto, role: MessageRole): String? {
        val isToolCall = role == MessageRole.ASSISTANT && message.recipient != null && message.recipient != EVERYONE
        if (message.isHidden || isToolCall || message.contentKind !in TEXT_KINDS) return null
        val parts = message.textParts.map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return pictureLabel.takeIf { role == MessageRole.USER && message.hasOtherParts }
        return parts.joinToString("\n\n").clipped(MAXIMUM_MESSAGE_LENGTH)
    }

    companion object {
        /** The most chats taken from one file. The rest are taken when the file is chosen again. */
        const val MAXIMUM_CONVERSATIONS = 5_000

        /** The most characters kept of one message. */
        const val MAXIMUM_MESSAGE_LENGTH = 100_000

        /** The roles whose messages are kept. */
        private val ROLES = mapOf("user" to MessageRole.USER, "assistant" to MessageRole.ASSISTANT)

        /** The kinds of content that are text the reader saw. */
        private val TEXT_KINDS = setOf("text", "multimodal_text")

        /** Whom a message the reader saw is addressed to. */
        private const val EVERYONE = "all"

        /** What everything derived here is named under, so that it cannot meet an identifier made any other way. */
        private const val NAMESPACE = "hearth.import.chatgpt/"

        /** Below this a whole number of seconds is written out in full, as the iPhone app writes it. */
        private const val LARGEST_PLAIN_NUMBER = 9_007_199_254_740_992.0
        private const val SMALLEST_PLAIN_NUMBER = 1e-4
        private const val MILLISECONDS = 1000
        private const val UUID_LENGTH = 16
        private const val VERSION_BYTE = 6
        private const val VARIANT_BYTE = 8

        private fun milliseconds(seconds: Double): Long = (seconds * MILLISECONDS).toLong()

        /**
         * The nodes of the chat as it was last shown, first to last: from `current_node` up through each parent and
         * turned round, or, in a file that names no current node, from the root down through each last child.
         */
        private fun shownPath(dto: ChatGptConversationDto): List<String> {
            val path = mutableListOf<String>()
            val visited = mutableSetOf<String>()
            val current = dto.currentNode?.takeIf { it in dto.mapping }
            // The root is the node with no parent in the tree. Were there several, the first by name that leads anywhere.
            val roots = dto.mapping.filter { it.value.parent?.let(dto.mapping::get) == null }.toSortedMap()
            var next = current ?: (roots.entries.firstOrNull { it.value.children.isNotEmpty() } ?: roots.entries.firstOrNull())?.key
            while (next != null && visited.add(next)) {
                val node = dto.mapping[next] ?: break
                path += next
                next = if (current != null) node.parent else node.children.lastOrNull()
            }
            return if (current != null) path.reversed() else path
        }

        /**
         * What names the chat in the export. A file that gives a chat no identifier names it by its time and title,
         * which still makes the same chat of the same file.
         */
        private fun sourceId(dto: ChatGptConversationDto): String =
            dto.id?.takeIf { it.isNotEmpty() } ?: "untitled/${plain(dto.createTime ?: 0.0)}/${dto.title.orEmpty()}"

        /**
         * A number of seconds as the iPhone app writes one into a name, so that both name a chat without an
         * identifier alike: in full and with its decimal point, never with an exponent, for any time a file holds.
         */
        private fun plain(seconds: Double): String = when {
            abs(seconds) >= LARGEST_PLAIN_NUMBER -> seconds.toString()
            seconds == floor(seconds) -> "${seconds.toLong()}.0"
            abs(seconds) >= SMALLEST_PLAIN_NUMBER -> BigDecimal(seconds.toString()).toPlainString()
            else -> seconds.toString()
        }

        /** The identifier the chat has in Hearth, always the same for the same chat of an export. */
        internal fun conversationId(dto: ChatGptConversationDto): ConversationId = ConversationId(uuid(sourceId(dto)))

        /** A name-based identifier (RFC 4122 version 5, from the SHA-1 of the name), the same on every device. */
        internal fun uuid(name: String): String {
            val bytes = MessageDigest.getInstance("SHA-1").digest((NAMESPACE + name).toByteArray()).copyOf(UUID_LENGTH)
            bytes[VERSION_BYTE] = ((bytes[VERSION_BYTE].toInt() and 0x0F) or 0x50).toByte()
            bytes[VARIANT_BYTE] = ((bytes[VARIANT_BYTE].toInt() and 0x3F) or 0x80).toByte()
            val buffer = ByteBuffer.wrap(bytes)
            return UUID(buffer.long, buffer.long).toString()
        }
    }
}
