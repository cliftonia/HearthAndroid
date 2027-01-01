package app.hearth.domain

import app.hearth.data.HttpError
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Reading the chats into the index of meanings: one pass over the chats that are new or changed, a chat at a time
// and a few messages to a request, and what ends a pass or passes a chat over.

/** How the reading of one chat, or of one reference file, ended. */
internal enum class ReadEndKind {
    /** Every message of it is read. */
    WHOLE,

    /** The reading was asked to wait. */
    PAUSED,

    /** The chat has gone or become private since the reading began. */
    GONE,

    /** The server answered, and refused: only this chat is passed over. */
    FAILED,

    /** The server could not be reached, or the index was begun anew meanwhile: nothing more is asked. */
    STOPPED,

    /** The model now makes vectors of another length than those kept. */
    RESIZED,
}

/** What was read of one chat. */
private class Reading(
    val end: ReadEndKind,
    /** The chat as the index is to keep it; `null` when nothing was made of it. */
    val chat: MeaningIndex.Chat? = null,
    val vectorLength: Int = 0,
)

/** What is read of one message: which it is, its words as they are sent, and what they come to. */
private class MessageText(val id: UUID, val text: String, val fingerprint: Long)

/** Where one reading has its vectors made, what it asks as it goes, and the state of the index it began in. */
private class Pass(val target: MeaningSearchInteractor.Target, val hooks: MeaningSearchInteractor.Hooks, val generation: Int)

/** One reading of the chats. Throws only when the vectors turn out to be of another length than those kept. */
internal suspend fun MeaningSearchInteractor.pass(
    chats: List<MeaningSearchInteractor.KeyedChat>,
    target: MeaningSearchInteractor.Target,
    hooks: MeaningSearchInteractor.Hooks,
): MeaningSearchInteractor.PassEndKind {
    val before = currentIndex(target)
    // Taken once the index is the model's own, which may itself have begun a new generation.
    val pass = Pass(target, hooks, generation)
    val isDiscarded = before != null && !before.isMadeBy(target.model, target.baseUrl)
    // Chats let go of, or a whole index made with another model or server, are reason enough to write the file again.
    if (index?.keepOnly(chats.map { it.key }.toSet()) == true || isDiscarded) unsavedCount += 1
    savedAt = now()
    val pending = chats
        .filter { index?.chats?.get(it.key)?.modifiedAt != it.chat.modifiedAt && tried[it.key] != it.chat.modifiedAt }
        .sortedByDescending { it.chat.updatedAt }
    hooks.onProgress(progress(chats))
    var end = MeaningSearchInteractor.PassEndKind.FINISHED
    var failureCount = 0
    for (chat in pending) {
        val reading = read(chat, pass)
        // Cleared, or begun again for another model, while the server was asked: nothing of this reading is kept.
        if (pass.generation != generation) return MeaningSearchInteractor.PassEndKind.STOPPED
        unsavedCount += take(reading, chat)
        hooks.onProgress(progress(chats))
        if (isSaveDue()) save(pass.generation)
        failureCount = if (reading.end == ReadEndKind.FAILED) failureCount + 1 else 0
        val ended = passEnd(reading.end, failureCount)
        if (ended != null) {
            end = ended
            break
        }
    }
    if (unsavedCount > 0) save(pass.generation)
    return end
}

/** How a pass ends after a chat, or a file, was read so, or `null` when it goes on with the next. */
internal fun passEnd(end: ReadEndKind, failureCount: Int): MeaningSearchInteractor.PassEndKind? = when (end) {
    ReadEndKind.WHOLE, ReadEndKind.GONE, ReadEndKind.RESIZED -> null
    ReadEndKind.FAILED -> if (failureCount >= MeaningSearchInteractor.FAILURE_LIMIT) MeaningSearchInteractor.PassEndKind.STOPPED else null
    ReadEndKind.PAUSED -> MeaningSearchInteractor.PassEndKind.PAUSED
    ReadEndKind.STOPPED -> MeaningSearchInteractor.PassEndKind.STOPPED
}

/**
 * Takes what was read of a chat into the index, and says how much there is now to write to the file. A chat that
 * has gone is let go of; one the server refused is remembered, so that it is not asked about again until it changes.
 */
private fun MeaningSearchInteractor.take(reading: Reading, chat: MeaningSearchInteractor.KeyedChat): Int {
    when (reading.end) {
        ReadEndKind.RESIZED -> throw MeaningSearchInteractor.LengthChanged()
        ReadEndKind.GONE -> return if (index?.remove(chat.key) == true) 1 else 0
        ReadEndKind.FAILED -> tried[chat.key] = chat.chat.modifiedAt
        ReadEndKind.WHOLE, ReadEndKind.PAUSED, ReadEndKind.STOPPED -> Unit
    }
    val read = reading.chat ?: return 0
    if (index?.set(read, chat.key, reading.vectorLength) != true) throw MeaningSearchInteractor.LengthChanged()
    return max(read.messageIds.size, 1)
}

/**
 * One chat as the index keeps it: the vectors kept for the messages whose words are unchanged, and new ones from
 * the server for the rest, a few at a time. A message the server makes nothing usable of is left out.
 *
 * A reading broken off, by a wait or a failure, keeps the vectors made by then under a stamp that is not the chat's
 * ([MeaningIndex.UNFINISHED_STAMP]), so that only the rest is asked for the next time. Of a chat that has gone or
 * become private nothing is kept, whether it went before a request or while the server answered one.
 */
private suspend fun MeaningSearchInteractor.read(chat: MeaningSearchInteractor.KeyedChat, pass: Pass): Reading {
    // Asked before the chat's words are gone through, which for a long chat is work in itself.
    interruption(chat, pass)?.let { return Reading(it) }
    val prefix = EmbeddingModelRule.prefixes(pass.target.model).document
    val texts = chat.chat.messages.mapNotNull { message ->
        val id = MeaningIndex.key(message.id.raw) ?: return@mapNotNull null
        MeaningIndex.text(message)?.let { MessageText(id, it, MeaningIndex.fingerprint(it)) }
    }
    val vectors = texts.map { index?.vector(it.id, it.fingerprint, chat.key) }.toMutableList()
    val missing = vectors.indices.filter { vectors[it] == null }
    var end = ReadEndKind.WHOLE
    for (start in missing.indices step MeaningSearchInteractor.BATCH_SIZE) {
        val places = missing.subList(start, min(start + MeaningSearchInteractor.BATCH_SIZE, missing.size))
        val broken = (if (start > 0) interruption(chat, pass) else null) ?: made(places.map { prefix + texts[it].text }, places, vectors, pass.target)
        if (broken != null) {
            end = broken
            break
        }
    }
    if (missing.isNotEmpty()) end = afterAsking(end, chat, pass)
    // Gone, or broken off before any vector was made: there is nothing new to keep.
    val hasNew = vectors.count { it != null } > texts.size - missing.size
    if (end != ReadEndKind.WHOLE && (end == ReadEndKind.GONE || !hasNew)) return Reading(end)
    return reading(end, if (end == ReadEndKind.WHOLE) chat.chat.modifiedAt else MeaningIndex.UNFINISHED_STAMP, texts, vectors)
}

/**
 * How a chat's reading ended, asked once more whether the chat is wanted now that the server has been: one that went
 * or became private while its last request was there, which for a short chat is its only one, has gone, and nothing
 * of it is kept.
 */
private fun afterAsking(end: ReadEndKind, chat: MeaningSearchInteractor.KeyedChat, pass: Pass): ReadEndKind =
    if (end != ReadEndKind.GONE && !pass.hooks.isWanted(chat.chat.id)) ReadEndKind.GONE else end

/**
 * What was read of a chat as the index keeps it under the given stamp: the messages a vector was made of, in their
 * order. Vectors that are not all of one length say that the model now makes another ([ReadEndKind.RESIZED]).
 */
private fun reading(end: ReadEndKind, stamp: Long, texts: List<MessageText>, vectors: List<ByteArray?>): Reading {
    val kept = texts.indices.filter { vectors[it] != null }
    val stored = kept.mapNotNull { vectors[it] }
    val vectorLength = stored.firstOrNull()?.size ?: 0
    if (stored.any { it.size != vectorLength }) return Reading(ReadEndKind.RESIZED)
    val read = MeaningIndex.Chat(
        modifiedAt = stamp,
        messageIds = kept.map { texts[it].id },
        fingerprints = LongArray(kept.size) { texts[kept[it]].fingerprint },
        vectors = ByteArray(stored.size * vectorLength).also { all -> stored.forEachIndexed { place, vector -> vector.copyInto(all, place * vectorLength) } },
    )
    return Reading(end, read, vectorLength)
}

/**
 * Asks the server for the vectors of the texts, which are the chat's at the given places, and keeps them there.
 * Returns how the chat's reading is broken off when the server fails, and `null` when it answered.
 */
private suspend fun MeaningSearchInteractor.made(
    texts: List<String>,
    places: List<Int>,
    vectors: MutableList<ByteArray?>,
    target: MeaningSearchInteractor.Target,
): ReadEndKind? = try {
    val made = provider.embed(target.baseUrl, target.model, texts)
    places.zip(made).forEach { (place, vector) -> vectors[place] = MeaningIndex.stored(vector) }
    null
} catch (cancelled: CancellationException) {
    // The reading itself was cancelled, or only the request: the first ends here, the second stops the reading.
    currentCoroutineContext().ensureActive()
    ReadEndKind.STOPPED
} catch (failure: Exception) {
    // Only what kind of failure it was is logged, never what was being read.
    log("A chat was not read for search by meaning: ${failure.javaClass.simpleName}")
    if (isOutage(failure)) ReadEndKind.STOPPED else ReadEndKind.FAILED
}

/**
 * Why a chat is not to be read further, if there is a reason: the index was begun anew, the chat has gone or become
 * private, or the reading is to wait. A reading that was cancelled ends here.
 */
private suspend fun MeaningSearchInteractor.interruption(chat: MeaningSearchInteractor.KeyedChat, pass: Pass): ReadEndKind? {
    currentCoroutineContext().ensureActive()
    return when {
        pass.generation != generation -> ReadEndKind.STOPPED
        !pass.hooks.isWanted(chat.chat.id) -> ReadEndKind.GONE
        pass.hooks.isPaused() -> ReadEndKind.PAUSED
        else -> null
    }
}

/**
 * Whether a failure says the server cannot be reached at all, and not that the server refused what it was sent: a
 * refusal by status and an answer that cannot be read are the server's own ([HttpError]), and every other failure
 * of the connection is an outage.
 */
internal fun isOutage(failure: Exception): Boolean = failure is IOException && failure !is HttpError

/** How much of the chats has been read. A chat not yet read is counted by the messages likely to be read. */
private fun MeaningSearchInteractor.progress(chats: List<MeaningSearchInteractor.KeyedChat>): MeaningIndexProgress {
    var read = 0
    var total = 0
    for (chat in chats) {
        val kept = index?.chats?.get(chat.key)
        if (kept != null && kept.modifiedAt == chat.chat.modifiedAt) {
            read += kept.messageIds.size
            total += kept.messageIds.size
        } else {
            total += chat.chat.messages.count(MeaningIndex::isLikelyRead)
        }
    }
    return MeaningIndexProgress(read, total)
}
