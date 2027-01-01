package app.hearth.domain

/** Where a message stands among the versions at its point, counting from zero, and how many there are. */
data class VersionPlace(val index: Int, val count: Int)

/**
 * Keeps what followed a message when it is edited, as another version of the chat from that point, and swaps such
 * versions with the thread on screen.
 *
 * The versions at one point are the message on screen there, with all that follows it, and every branch that hangs
 * from the message before it. They are numbered by when their first message was written, so a version keeps its
 * number whichever of them is on screen. A branch that hangs from a message inside a set-aside version stays in the
 * list untouched, and is offered again when that version returns.
 */
object MessageVersions {
    /** The most versions kept at one point. Making one more drops the oldest of those set aside there. */
    const val MAXIMUM_COUNT = 10

    /**
     * The most bytes of pictures and of text read from files held in the versions set aside. Setting one more aside
     * drops the oldest of them all until the rest fit, so that editing messages with photos does not grow the chat
     * without end.
     */
    const val MAXIMUM_ATTACHMENT_BYTES = 8 * 1024 * 1024

    /**
     * The chat cut short before the given message, with that message and all after it set aside as a branch. Called
     * before a message that takes their place is written. A message not in the thread changes nothing.
     */
    fun settingAside(messageId: MessageId, conversation: Conversation): Conversation {
        val index = conversation.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return conversation
        val parentId = conversation.messages.getOrNull(index - 1)?.id
        val aside = MessageBranch(parentId = parentId, messages = conversation.messages.drop(index))
        // Room is left for the message about to be written. The version just left is the last to be dropped.
        val others = siblings(parentId, conversation.branches)
        val dropped = others.dropLast(maxOf(0, MAXIMUM_COUNT - 2)).map { it.id }.toSet()
        var kept = removing(dropped, conversation.branches)
        // The version just left is never dropped for its size, even when it alone is over the budget.
        while (kept.isNotEmpty() && attachmentBytes(kept + aside) > MAXIMUM_ATTACHMENT_BYTES) {
            kept = removing(setOf(kept.first().id), kept)
        }
        return conversation.copy(messages = conversation.messages.take(index), branches = kept + aside)
    }

    /**
     * How many bytes of pictures and of text read from files the given versions hold. A picture is kept in Base64,
     * four characters to three bytes, and is counted as the bytes it stands for, as the iPhone app counts it.
     */
    internal fun attachmentBytes(branches: List<MessageBranch>): Long = branches.sumOf { branch ->
        branch.messages.sumOf { message ->
            message.images.sumOf { it.length.toLong() * 3 / 4 } + message.documents.sumOf { it.text.encodeToByteArray().size.toLong() }
        }
    }

    /**
     * Where the given message stands among the versions at its point; `null` for a message that is not in the
     * thread. A count of one means there is nothing to step between.
     */
    fun versions(messageId: MessageId, conversation: Conversation): VersionPlace? {
        val index = conversation.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return null
        if (conversation.branches.isEmpty()) return VersionPlace(0, 1)
        val others = siblings(conversation.messages.getOrNull(index - 1)?.id, conversation.branches)
        val shown = conversation.messages[index]
        return VersionPlace(others.count { isOrdered(it.messages.first(), shown) }, others.size + 1)
    }

    /**
     * The chat showing the version the given number of places on from the one the message belongs to: the thread
     * from that message on is set aside, and the chosen branch takes its place. A place outside the versions, or a
     * message not in the thread, changes nothing.
     */
    fun switching(messageId: MessageId, offset: Int, conversation: Conversation): Conversation {
        val index = conversation.messages.indexOfFirst { it.id == messageId }
        val place = versions(messageId, conversation)
        if (offset == 0 || index < 0 || place == null) return conversation
        val parentId = conversation.messages.getOrNull(index - 1)?.id
        val others = siblings(parentId, conversation.branches)
        // The others are in order without the shown version, which stands at `place.index` among them all.
        val target = place.index + offset
        if (target < 0 || target >= place.count) return conversation
        val chosen = others[if (target > place.index) target - 1 else target]
        val aside = MessageBranch(parentId = parentId, messages = conversation.messages.drop(index))
        return conversation.copy(
            messages = conversation.messages.take(index) + chosen.messages,
            branches = conversation.branches.filter { it.id != chosen.id } + aside,
        )
    }

    /** The branches that hang from the given message, oldest first. One with no messages, which nothing here makes, is passed over. */
    private fun siblings(parentId: MessageId?, branches: List<MessageBranch>): List<MessageBranch> =
        branches.filter { it.parentId == parentId && it.messages.isNotEmpty() }
            .sortedWith { first, second ->
                when {
                    isOrdered(first.messages.first(), second.messages.first()) -> -1
                    isOrdered(second.messages.first(), first.messages.first()) -> 1
                    else -> 0
                }
            }

    /**
     * Whether the version beginning with the first message is numbered before the one beginning with the second: the
     * older first, and of two written at the same moment the one with the lower identifier. Identifiers are compared
     * in capitals, as the iPhone app writes them, so that both number the versions alike.
     */
    private fun isOrdered(first: Message, second: Message): Boolean =
        if (first.createdAt != second.createdAt) first.createdAt < second.createdAt else first.id.raw.uppercase() < second.id.raw.uppercase()

    /**
     * The branches without the given ones, and without any that hung from a message inside one that was removed,
     * however deep, so that none is left that could never be reached.
     */
    private fun removing(ids: Set<MessageBranchId>, branches: List<MessageBranch>): List<MessageBranch> {
        var kept = branches
        var removed = kept.filter { it.id in ids }
        while (removed.isNotEmpty()) {
            val gone = removed.map { it.id }.toSet()
            val orphaned = removed.flatMap { it.messages }.map { it.id }.toSet()
            kept = kept.filter { it.id !in gone }
            removed = kept.filter { it.parentId in orphaned }
        }
        return kept
    }
}
