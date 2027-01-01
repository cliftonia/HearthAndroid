package app.hearth.domain

import java.util.UUID
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Reading the projects' reference files into the index of passages, and finding the passages nearest in meaning to a
// question. It is the reading of the chats over again: the same server and model, the same vectors, the same waiting
// while a reply is written, and the same counting of clearings, so that a reading under way when the index is cleared
// or begun again for another model adds nothing to the new one.

/**
 * What a reading of the files asks, and tells, as it goes. The two plain questions are asked away from the main
 * thread, and must be safe to answer there.
 */
class DocumentHooks(
    /** Whether the reading is to wait. While it says so nothing is sent, and the reading ends. */
    val isPaused: () -> Boolean = { false },
    /** The text of a file as it is kept now; `null` for one that has gone. */
    val text: suspend (String) -> String? = { null },
    /** Whether a file is still one to read, by the projects as they are now and not as they were when the reading began. */
    val isWanted: (String) -> Boolean = { true },
    /** Told how many of a file's passages have been read, as the reading begins and after each request. */
    val onProgress: suspend (String, MeaningIndexProgress) -> Unit = { _, _ -> },
)

/** What stands for a passage with no words in it, which a server may refuse to make a vector of. */
internal const val BLANK_PASSAGE = "-"

/** A file that may be read, with its identifier as the index knows it. */
private class KeyedDocument(val key: UUID, val document: ProjectDocument)

/** Where one reading of the files has its vectors made, what it asks as it goes, and the state of the index it began in. */
private class DocumentPass(val target: MeaningSearchInteractor.Target, val hooks: DocumentHooks, val generation: Int)

private fun keyed(document: ProjectDocument): KeyedDocument? = MeaningIndex.key(document.id.lowercase())?.let { KeyedDocument(it, document) }

// Reading the files

/**
 * Reads into the index the passages of the given files that are not read yet, a file at a time and a few passages to
 * a request, and lets go of every file not among them. A file whose text comes to what it did when it was read is not
 * read again, and one broken off is taken up where it stopped. One reading of the files runs at a time.
 */
suspend fun MeaningSearchInteractor.updateDocuments(
    documents: List<ProjectDocument>,
    target: MeaningSearchInteractor.Target,
    hooks: DocumentHooks = DocumentHooks(),
): MeaningSearchInteractor.PassEndKind = withContext(confined) {
    if (!EmbeddingModelRule.allows(target.model) || isReadingDocuments) return@withContext MeaningSearchInteractor.PassEndKind.STOPPED
    isReadingDocuments = true
    try {
        val files = documents.mapNotNull(::keyed)
        try {
            documentPass(files, target, hooks)
        } catch (changed: MeaningSearchInteractor.LengthChanged) {
            // The vectors are of a new length: everything is read again, once.
            passages = PassageIndex(target.model, MeaningIndex.fingerprint(target.baseUrl))
            triedDocuments.clear()
            try {
                documentPass(files, target, hooks)
            } catch (again: MeaningSearchInteractor.LengthChanged) {
                MeaningSearchInteractor.PassEndKind.STOPPED
            }
        }
    } finally {
        isReadingDocuments = false
    }
}

/**
 * Lets go of what was read of the given files, as when they are removed from a project or their project is deleted,
 * and writes the file again without them.
 */
suspend fun MeaningSearchInteractor.forgetDocuments(ids: List<String>) = withContext(confined) {
    readFiles()
    val gone = ids.mapNotNull { MeaningIndex.key(it.lowercase()) }
    val kept = passages ?: return@withContext
    if (gone.count { kept.remove(it) } > 0) savePassages(generation)
}

/** One reading of the files. Throws only when the vectors turn out to be of another length than those kept. */
private suspend fun MeaningSearchInteractor.documentPass(
    files: List<KeyedDocument>,
    target: MeaningSearchInteractor.Target,
    hooks: DocumentHooks,
): MeaningSearchInteractor.PassEndKind {
    currentIndex(target)
    val pass = DocumentPass(target, hooks, generation)
    if (passages?.keepOnly(files.map { it.key }.toSet()) == true) unsavedPassageCount += 1
    passagesSavedAt = now()
    for (file in files) {
        val kept = passages?.files?.get(file.key)?.takeIf { it.fingerprint == file.document.fingerprint } ?: continue
        hooks.onProgress(file.document.id, MeaningIndexProgress(passages?.readCount(file.key, kept.fingerprint) ?: 0, kept.passageCount))
    }
    val pending = files.filter { file ->
        passages?.isWhole(file.key, file.document.fingerprint) != true && triedDocuments[file.key] != file.document.fingerprint
    }
    var end = MeaningSearchInteractor.PassEndKind.FINISHED
    var failureCount = 0
    for (file in pending) {
        val reading = read(file, pass)
        // Cleared, or begun again for another model, while the server was asked: nothing more of this reading is kept.
        if (pass.generation != generation) return MeaningSearchInteractor.PassEndKind.STOPPED
        if (reading == ReadEndKind.FAILED) triedDocuments[file.key] = file.document.fingerprint
        failureCount = if (reading == ReadEndKind.FAILED) failureCount + 1 else 0
        val ended = passEnd(reading, failureCount)
        if (ended != null) {
            end = ended
            break
        }
    }
    if (unsavedPassageCount > 0) savePassages(pass.generation)
    return end
}

/**
 * One file as it is being read: its passages as they are sent, how many of them are read, and their vectors so far,
 * in room made once for all the file's passages rather than made anew, a little longer, at each request.
 */
private class FileReading(val file: KeyedDocument, val parts: List<String>, var place: Int, private var vectors: ByteArray, private var length: Int) {
    /** Takes in one request's vectors after those read before, and gives what is now read of the file, for the index. */
    fun taking(made: ByteArray, vectorLength: Int): PassageIndex.File {
        if (length + made.size > vectors.size) vectors = vectors.copyOf(maxOf(length + made.size, parts.size * vectorLength))
        made.copyInto(vectors, length)
        length += made.size
        return PassageIndex.File(file.document.fingerprint, parts.size, vectors, length)
    }
}

/**
 * Reads the passages of one file that are not read yet, from where the last reading of it stopped, and says how it
 * ended. What is made is taken into the index request by request, so a reading broken off keeps everything made by
 * then; and the index's file is written as it goes under the chats' rule, asked after each request, since one long
 * book is many minutes' reading.
 */
private suspend fun MeaningSearchInteractor.read(file: KeyedDocument, pass: DocumentPass): ReadEndKind {
    interruption(pass)?.let { return it }
    val reading = opened(file, pass) ?: return ReadEndKind.GONE
    var end = if (pass.generation != generation) ReadEndKind.STOPPED else null
    while (end == null) {
        end = step(reading, pass) ?: if (reading.place >= reading.parts.size) ReadEndKind.WHOLE else interruption(pass)
    }
    return end
}

/**
 * A file ready to be read on: its text cut into passages, and what was read of it before, if its text and its
 * cutting are what they were. `null` for a file whose text has gone, or is no longer what its project says of it,
 * which is left for the reading after the next save.
 */
private suspend fun MeaningSearchInteractor.opened(file: KeyedDocument, pass: DocumentPass): FileReading? {
    val text = pass.hooks.text(file.document.id)?.takeIf { MeaningIndex.fingerprint(it) == file.document.fingerprint } ?: return null
    val parts = PassageFinder().passages(text).map { it.collapsingWhitespace.ifEmpty { BLANK_PASSAGE } }
    val kept = passages?.files?.get(file.key)
    val place = if (kept?.passageCount == parts.size) passages?.readCount(file.key, file.document.fingerprint) ?: 0 else 0
    val dimension = passages?.dimension ?: 0
    // What was read before, in room of its own for the whole file: the index goes on holding what it held.
    return FileReading(file, parts, place, kept?.vectors?.copyOf(parts.size * dimension) ?: ByteArray(0), place * dimension)
}

/**
 * Sends the next few passages of a file and keeps what comes back. Says how the reading of the file ended, or `null`
 * while it goes on.
 *
 * After the answer the file is asked about once more ([DocumentHooks.isWanted]): of one removed from its project
 * while the server was asked nothing is kept, and nothing more of it is sent.
 */
private suspend fun MeaningSearchInteractor.step(reading: FileReading, pass: DocumentPass): ReadEndKind? {
    val prefix = EmbeddingModelRule.prefixes(pass.target.model).document
    val batch = reading.parts.subList(reading.place, min(reading.place + MeaningSearchInteractor.BATCH_SIZE, reading.parts.size)).map { prefix + it }
    val made = try {
        if (batch.isEmpty()) emptyList() else provider.embed(pass.target.baseUrl, pass.target.model, batch).map(::keptVector)
    } catch (cancelled: CancellationException) {
        // The reading itself was cancelled, or only the request: the first ends here, the second stops the reading.
        currentCoroutineContext().ensureActive()
        return ReadEndKind.STOPPED
    } catch (failure: Exception) {
        // Only what kind of failure it was is logged, never what was being read.
        log("A file was not read for search by meaning: ${failure.javaClass.simpleName}")
        return if (isOutage(failure)) ReadEndKind.STOPPED else ReadEndKind.FAILED
    }
    val isWanted = pass.hooks.isWanted(reading.file.document.id)
    if (pass.generation != generation) return ReadEndKind.STOPPED
    if (!isWanted) {
        if (passages?.remove(reading.file.key) == true) unsavedPassageCount += 1
        return ReadEndKind.GONE
    }
    keep(made, batch.size, reading, pass)
    return null
}

/** Takes one request's vectors into the index, writes its file if that is due, and tells how far the file is read. */
private suspend fun MeaningSearchInteractor.keep(made: List<ByteArray>, asked: Int, reading: FileReading, pass: DocumentPass) {
    val document = reading.file.document
    val vectorLength = made.firstOrNull()?.size ?: passages?.dimension ?: 0
    val read = reading.taking(joined(made, asked, passages?.dimension ?: 0), vectorLength)
    if (passages?.set(read, reading.file.key, vectorLength) != true) throw MeaningSearchInteractor.LengthChanged()
    reading.place += asked
    unsavedPassageCount += asked
    if (isSaveDue(unsavedPassageCount, passagesSavedAt)) savePassages(pass.generation)
    pass.hooks.onProgress(document.id, MeaningIndexProgress(reading.place, reading.parts.size))
}

/**
 * The vectors the server made of one request's passages, one after another. Throws when there is not one for each
 * passage asked about, or they are not all of one length: the first's, or the index's where none came.
 */
private fun joined(made: List<ByteArray>, asked: Int, vectorLength: Int): ByteArray {
    val length = made.firstOrNull()?.size ?: vectorLength
    if (made.size != asked || made.any { it.size != length }) throw MeaningSearchInteractor.LengthChanged()
    return ByteArray(made.size * length).also { all -> made.forEachIndexed { place, vector -> vector.copyInto(all, place * length) } }
}

/** A vector as it is kept; one the server made nothing usable of is kept as zeros, which is like nothing. */
private fun keptVector(vector: FloatArray): ByteArray = MeaningIndex.stored(vector) ?: ByteArray(vector.size)

/** Why the files are not to be read further, if there is a reason: the index was begun anew, or the reading is to wait. */
private suspend fun MeaningSearchInteractor.interruption(pass: DocumentPass): ReadEndKind? {
    currentCoroutineContext().ensureActive()
    return when {
        pass.generation != generation -> ReadEndKind.STOPPED
        pass.hooks.isPaused() -> ReadEndKind.PAUSED
        else -> null
    }
}

// Finding passages

/**
 * The passages of the given files nearest in meaning to the question, nearest first, as many as the allowance of
 * characters holds, with no file given more than its share ([PassageIndex.fit]).
 *
 * `null` when they cannot be told: a file among them is not wholly read yet, the server does not make a vector of
 * the question in time, or nothing in the files is near it. The caller then chooses by words instead. The question
 * is sent to the server and kept nowhere.
 *
 * @param loadText The text of a file as it is kept now, from which the passages chosen are cut.
 */
suspend fun MeaningSearchInteractor.nearestPassages(
    question: String,
    documents: List<ProjectDocument>,
    target: MeaningSearchInteractor.Target,
    loadText: suspend (String) -> String?,
): List<DocumentPassage>? = withContext(confined) {
    val words = question.collapsingWhitespace
    val isAsked = words.codePointCount(0, words.length) >= MeaningSearchInteractor.MINIMUM_QUERY_LENGTH && EmbeddingModelRule.allows(target.model)
    val files = documents.mapNotNull(::keyed)
    if (!isAsked || files.isEmpty() || files.size != documents.size) return@withContext null
    currentIndex(target)
    if (!files.all { passages?.isWhole(it.key, it.document.fingerprint) == true }) return@withContext null
    val vector = queryVector(words.firstCodePoints(MeaningIndex.TEXT_LIMIT), target) ?: return@withContext null
    // Another model may have been chosen while the server was asked.
    val index = passages?.takeIf { it.isMadeBy(target.model, target.baseUrl) } ?: return@withContext null
    val hits = index.nearest(vector, files.map { it.key })
    val cut = mutableMapOf<UUID, List<DocumentPassage>>()
    for (file in files.filter { file -> hits.any { it.documentId == file.key } }) {
        // A file changed since it was read gives nothing: its places are no longer its passages.
        val text = loadText(file.document.id)?.takeIf { MeaningIndex.fingerprint(it) == file.document.fingerprint } ?: continue
        cut[file.key] = DocumentPassage.all(AttachedDocument(file.document.id, file.document.name, text))
    }
    val candidates = hits.mapNotNull { hit -> cut[hit.documentId]?.getOrNull(hit.place) }
    PassageIndex.fit(candidates, PromptBuilder.MAXIMUM_PROJECT_DOCUMENTS_LENGTH).ifEmpty { null }
}
