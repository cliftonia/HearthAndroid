package app.hearth.domain

import app.hearth.data.ChatPersonaDto
import app.hearth.data.ConversationBodyDto
import app.hearth.data.DocumentDto
import app.hearth.data.DocumentSourceDto
import app.hearth.data.MemoryBodyDto
import app.hearth.data.MessageBranchDto
import app.hearth.data.MessageDto
import app.hearth.data.ProjectBodyDto
import app.hearth.data.ReplyStatisticsDto
import app.hearth.data.ReplyVersionDto
import app.hearth.data.SearchSourceDto
import app.hearth.data.SyncWire
import app.hearth.data.TaskBodyDto
import app.hearth.data.TaskScheduleDto
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/** Why a received item could not be read into the app's models. */
class SyncMappingError(val kind: Kind) : Exception(kind.name) {
    enum class Kind {
        /** An identifier that should be a UUID is not one. */
        INVALID_IDENTIFIER,

        /** A message's role is not one this app knows. */
        UNKNOWN_ROLE,

        /** A picture is not standard Base64. */
        MALFORMED_PICTURE,

        /** A task's schedule is missing, of a kind this app does not know, or not complete. */
        UNKNOWN_SCHEDULE,
    }
}

/** A UUID written as every platform reads it, in lowercase; `null` if the text is not a UUID. */
internal fun canonicalUuid(text: String): String? = runCatching { UUID.fromString(text).toString() }.getOrNull()
    ?.takeIf { it.equals(text, ignoreCase = true) }

// From the wire

/**
 * A conversation from its synced body. A synced conversation is never private.
 *
 * @param modifiedAt The envelope's `updatedAt`, which is the conversation's own stamp from then on.
 */
internal fun conversationFrom(dto: ConversationBodyDto, id: ConversationId, modifiedAt: Long): Conversation = Conversation(
    id = id,
    title = dto.title.orEmpty(),
    modelId = dto.modelId?.let(::ModelId),
    messages = dto.messages.orEmpty().map(::messageFrom),
    isPinned = dto.isPinned ?: false,
    isPrivate = false,
    projectId = dto.projectId?.let(::canonicalUuid)?.let(::ProjectId),
    createdAt = dto.createdAt,
    updatedAt = dto.lastActivityAt ?: dto.createdAt,
    modifiedAt = modifiedAt,
    branches = dto.branches.orEmpty().mapNotNull(::branchFrom),
    isImported = dto.isImported ?: false,
    persona = dto.persona?.let(::personaFrom),
    tags = TagRule.cleaned(dto.tags.orEmpty()),
)

/** A chat's persona from its synced form; `null` for one with no instructions, which no app writes. */
internal fun personaFrom(dto: ChatPersonaDto): ChatPersona? =
    dto.instructions?.takeIf { it.isNotEmpty() }?.let { ChatPersona(name = dto.name.orEmpty(), instructions = it) }

/** A branch from its synced form; `null` for one with no messages, which no app writes. Fails on an identifier that is not a UUID. */
internal fun branchFrom(dto: MessageBranchDto): MessageBranch? {
    fun unreadable(): Nothing = throw SyncMappingError(SyncMappingError.Kind.INVALID_IDENTIFIER)
    val id = canonicalUuid(dto.id) ?: unreadable()
    val parentId = dto.parentId?.let { canonicalUuid(it) ?: unreadable() }
    val messages = dto.messages.map(::messageFrom)
    if (messages.isEmpty()) return null
    return MessageBranch(id = MessageBranchId(id), parentId = parentId?.let(::MessageId), messages = messages)
}

/** The figures from their synced form; `null` when it holds none a server reported. */
internal fun statisticsFrom(dto: ReplyStatisticsDto): ReplyStatistics? =
    ReplyStatistics(dto.outputTokens, dto.generationSeconds, dto.promptTokens, dto.firstWordSeconds).takeUnless { it.isEmpty }

/** A message from its synced form. Fails on an identifier that is not a UUID, a role this app does not know, or a picture that is not Base64. */
internal fun messageFrom(dto: MessageDto): Message {
    val id = canonicalUuid(dto.id) ?: throw SyncMappingError(SyncMappingError.Kind.INVALID_IDENTIFIER)
    val role = when (dto.role) {
        "user" -> MessageRole.USER
        "assistant" -> MessageRole.ASSISTANT
        else -> throw SyncMappingError(SyncMappingError.Kind.UNKNOWN_ROLE)
    }
    val images = dto.images.orEmpty()
    images.forEach { image ->
        try {
            Base64.getDecoder().decode(image)
        } catch (failure: IllegalArgumentException) {
            throw SyncMappingError(SyncMappingError.Kind.MALFORMED_PICTURE)
        }
    }
    return Message(
        id = MessageId(id),
        role = role,
        text = dto.text.orEmpty(),
        thinking = dto.thinking.orEmpty(),
        thinkingSeconds = dto.thinkingSeconds,
        sources = dto.sources.orEmpty().mapNotNull(::sourceFrom),
        images = images,
        documents = dto.documents.orEmpty().map(::documentFrom),
        otherVersions = dto.otherVersions.orEmpty().map(::versionFrom),
        versionIndex = dto.versionIndex ?: 0,
        isResearch = dto.isResearch ?: false,
        createdAt = dto.createdAt,
        contextSummary = dto.contextSummary,
        modelId = dto.modelId?.let(::ModelId),
        statistics = dto.statistics?.let(::statisticsFrom),
        bookmarkedAt = dto.bookmarkedAt,
        documentSources = dto.documentSources.orEmpty().mapNotNull(::documentSourceFrom),
    )
}

internal fun versionFrom(dto: ReplyVersionDto) = ReplyVersion(
    text = dto.text.orEmpty(),
    thinking = dto.thinking.orEmpty(),
    thinkingSeconds = dto.thinkingSeconds,
    sources = dto.sources.orEmpty().mapNotNull(::sourceFrom),
    modelId = dto.modelId?.let(::ModelId),
    statistics = dto.statistics?.let(::statisticsFrom),
    documentSources = dto.documentSources.orEmpty().mapNotNull(::documentSourceFrom),
)

/** A cited passage from its synced form; `null` for one without a number, a place, or a file's identifier that is a UUID. */
internal fun documentSourceFrom(dto: DocumentSourceDto): DocumentSource? {
    val number = dto.number ?: return null
    val ordinal = dto.ordinal ?: return null
    val documentId = dto.documentId?.let { canonicalUuid(it.lowercase()) } ?: return null
    return DocumentSource(number, documentId, dto.name.orEmpty(), dto.page, ordinal, dto.excerpt.orEmpty())
}

internal fun documentSourceBody(source: DocumentSource) = DocumentSourceDto(
    number = source.number,
    documentId = source.documentId.lowercase(),
    name = source.name,
    page = source.page,
    ordinal = source.ordinal,
    excerpt = source.excerpt,
)

/**
 * A source from its synced form; `null` unless its address is a web page. A source from another device is only
 * ever a web page: anything else could place a call or open another app when tapped.
 */
internal fun sourceFrom(dto: SearchSourceDto): SearchSource? =
    if (SearchSource.isWebLink(dto.url)) SearchSource(dto.title.orEmpty(), dto.url, dto.snippet.orEmpty()) else null

/** A document from its synced form. One whose identifier is not a UUID is given a new one. */
internal fun documentFrom(dto: DocumentDto) = AttachedDocument(
    id = canonicalUuid(dto.id) ?: UUID.randomUUID().toString(),
    name = dto.name.orEmpty(),
    text = dto.text.orEmpty(),
)

/**
 * The reference files of a synced project, with their texts. Should two share an identifier, which no app writes,
 * the first is kept: each is kept on the device under its identifier.
 */
internal fun filesFrom(dto: ProjectBodyDto): List<AttachedDocument> = dto.documents.orEmpty().map(::documentFrom).distinctBy { it.id }

/**
 * A project from its synced body, listing what is kept of each of the given files, which are the body's
 * ([filesFrom]). [updatedAt] is the envelope's, which is when the project last changed.
 */
internal fun projectFrom(dto: ProjectBodyDto, files: List<AttachedDocument>, id: ProjectId, updatedAt: Long) = Project(
    id = id,
    name = dto.name.orEmpty(),
    instructions = dto.instructions.orEmpty(),
    documents = files.map(ProjectDocument::describing),
    createdAt = dto.createdAt,
    updatedAt = updatedAt,
)

/** A memory from its synced body. The short [handle] is this device's own and is given by the caller. */
internal fun memoryFrom(dto: MemoryBodyDto, handle: MemoryId, syncId: String, updatedAt: Long) = Memory(
    id = handle,
    text = dto.text,
    isFromUser = dto.isFromUser ?: false,
    createdAt = dto.createdAt,
    updatedAt = updatedAt,
    syncId = syncId,
)

/** A scheduled task from its synced body. [updatedAt] is the envelope's. Fails on a schedule this app cannot read. */
internal fun taskFrom(dto: TaskBodyDto, id: TaskId, updatedAt: Long) = ScheduledTask(
    id = id,
    title = dto.title.orEmpty(),
    prompt = dto.prompt.orEmpty(),
    model = dto.model.orEmpty(),
    schedule = scheduleFrom(dto.schedule ?: throw SyncMappingError(SyncMappingError.Kind.UNKNOWN_SCHEDULE)),
    isEnabled = dto.isEnabled ?: true,
    usesWebSearch = dto.usesWebSearch ?: false,
    lastRunAt = dto.lastRunAt,
    lastRunFailed = dto.lastRunFailed ?: false,
    createdAt = dto.createdAt ?: updatedAt,
    updatedAt = updatedAt,
)

internal fun scheduleFrom(dto: TaskScheduleDto): TaskSchedule {
    fun unreadable(): Nothing = throw SyncMappingError(SyncMappingError.Kind.UNKNOWN_SCHEDULE)
    val time = dto.time?.let(TaskTime::parse)
    val zone = dto.timeZone?.takeIf { it.isNotBlank() } ?: "UTC"
    return when (dto.kind) {
        "daily" -> TaskSchedule.Daily(time ?: unreadable(), zone)
        "weekly" -> TaskSchedule.Weekly(time ?: unreadable(), dto.weekday?.takeIf { it in 1..7 } ?: unreadable(), zone)
        "once" -> TaskSchedule.Once(dto.at?.toLong() ?: unreadable())
        else -> unreadable()
    }
}

// To the wire

/** A conversation's body as JSON, with the task that filed it, which `ConversationBodyDto` does not carry. */
internal fun conversationJson(conversation: Conversation): JsonObject {
    val written = SyncWire.toJson(ConversationBodyDto.serializer(), conversationBody(conversation))
    val taskId = conversation.taskId ?: return written
    return JsonObject(written + (SyncWire.TASK_ID to JsonPrimitive(taskId)))
}

internal fun conversationBody(conversation: Conversation) = ConversationBodyDto(
    schema = SyncWire.SCHEMA,
    title = conversation.title,
    modelId = conversation.modelId?.raw,
    isPinned = conversation.isPinned,
    projectId = conversation.projectId?.raw?.lowercase(),
    createdAt = conversation.createdAt,
    lastActivityAt = conversation.updatedAt,
    messages = conversation.messages.map(::messageBody),
    branches = conversation.branches.map(::branchBody).ifEmpty { null },
    persona = conversation.persona?.let { ChatPersonaDto(name = it.name, instructions = it.instructions) },
    isImported = true.takeIf { conversation.isImported },
    tags = conversation.tags.ifEmpty { null },
)

internal fun branchBody(branch: MessageBranch) = MessageBranchDto(
    id = branch.id.raw.lowercase(),
    parentId = branch.parentId?.raw?.lowercase(),
    messages = branch.messages.map(::messageBody),
)

internal fun statisticsBody(statistics: ReplyStatistics) = ReplyStatisticsDto(
    outputTokens = statistics.outputTokens,
    generationSeconds = statistics.generationSeconds,
    promptTokens = statistics.promptTokens,
    firstWordSeconds = statistics.firstWordSeconds,
)

internal fun messageBody(message: Message) = MessageDto(
    id = message.id.raw.lowercase(),
    role = when (message.role) {
        MessageRole.USER -> "user"
        MessageRole.ASSISTANT -> "assistant"
    },
    text = message.text,
    thinking = message.thinking,
    thinkingSeconds = message.thinkingSeconds,
    sources = message.sources.map(::sourceBody),
    images = message.images,
    documents = message.documents.map(::documentBody),
    otherVersions = message.otherVersions.map(::versionBody),
    versionIndex = message.versionIndex,
    isResearch = message.isResearch,
    createdAt = message.createdAt,
    contextSummary = message.contextSummary,
    modelId = message.modelId?.raw,
    statistics = message.statistics?.let(::statisticsBody),
    bookmarkedAt = message.bookmarkedAt,
    documentSources = message.documentSources.map(::documentSourceBody).ifEmpty { null },
)

internal fun versionBody(version: ReplyVersion) = ReplyVersionDto(
    text = version.text,
    thinking = version.thinking,
    thinkingSeconds = version.thinkingSeconds,
    sources = version.sources.map(::sourceBody),
    modelId = version.modelId?.raw,
    statistics = version.statistics?.let(::statisticsBody),
    documentSources = version.documentSources.map(::documentSourceBody).ifEmpty { null },
)

internal fun sourceBody(source: SearchSource) = SearchSourceDto(title = source.title, url = source.url, snippet = source.snippet)

internal fun documentBody(document: AttachedDocument) = DocumentDto(id = document.id.lowercase(), name = document.name, text = document.text)

/** A project's synced body, which carries the texts of its reference files: the given ones, read from where they are kept. */
internal fun projectBody(project: Project, files: List<AttachedDocument>) = ProjectBodyDto(
    schema = SyncWire.SCHEMA,
    name = project.name,
    instructions = project.instructions,
    documents = files.map(::documentBody),
    createdAt = project.createdAt,
)

internal fun memoryBody(memory: Memory) = MemoryBodyDto(
    schema = SyncWire.SCHEMA,
    text = memory.text,
    isFromUser = memory.isFromUser,
    createdAt = memory.createdAt,
)

internal fun taskBody(task: ScheduledTask) = TaskBodyDto(
    schema = SyncWire.SCHEMA,
    title = task.title,
    prompt = task.prompt,
    model = task.model,
    schedule = scheduleBody(task.schedule),
    isEnabled = task.isEnabled,
    usesWebSearch = task.usesWebSearch,
    lastRunAt = task.lastRunAt,
    lastRunFailed = task.lastRunFailed,
    createdAt = task.createdAt,
)

internal fun scheduleBody(schedule: TaskSchedule) = when (schedule) {
    is TaskSchedule.Daily -> TaskScheduleDto(kind = "daily", time = schedule.time.wire, timeZone = schedule.timeZone)
    is TaskSchedule.Weekly -> TaskScheduleDto(kind = "weekly", time = schedule.time.wire, weekday = schedule.weekday, timeZone = schedule.timeZone)
    is TaskSchedule.Once -> TaskScheduleDto(kind = "once", at = schedule.atSeconds.toDouble())
}
