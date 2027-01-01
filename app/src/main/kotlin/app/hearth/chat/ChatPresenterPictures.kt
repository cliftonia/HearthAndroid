package app.hearth.chat

import android.content.res.Resources
import android.util.Log
import app.hearth.R
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.ImageError
import app.hearth.domain.ImageModelKind
import app.hearth.domain.ImageProgress
import app.hearth.domain.ImageRequest
import app.hearth.domain.ImageRequestPlanner
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.ServerSettings
import app.hearth.domain.titleAfterSending
import app.hearth.shared.ErrorViewConfiguration
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Making, changing and enlarging pictures. The picture server does this work; the chat model takes no part.

/** What the picture server is asked to do with a message. */
enum class PictureWorkKind { CREATE, CHANGE, ENLARGE }

/** The words kept with a picture, in the user's language: they are saved in the conversation, so they are settled when it is made. */
class PictureWords(
    /** The title of a chat that begins with a photo and no words. */
    val title: String,
    /** The note under a picture: what was done and how many seconds it took. */
    val caption: (PictureWorkKind, Int) -> String,
) {
    companion object {
        fun live(resources: Resources): PictureWords = PictureWords(
            title = resources.getString(R.string.picture_title),
            caption = { kind, seconds ->
                val words = when (kind) {
                    PictureWorkKind.CREATE -> R.plurals.picture_created
                    PictureWorkKind.CHANGE -> R.plurals.picture_changed
                    PictureWorkKind.ENLARGE -> R.plurals.picture_enlarged
                }
                resources.getQuantityString(words, seconds, seconds)
            },
        )
    }
}

/** The model new pictures are made with: the one chosen if the server has it, otherwise the first it offers. */
fun ChatViewModel.selectedPictureModel(settings: ServerSettings): ImageModelKind? =
    settings.imageModel?.takeIf { it in pictureModels } ?: ImageModelKind.preferred(pictureModels)

/**
 * Turns picture mode on or off. While it is on, what is sent asks for a picture, and the composer's model chip
 * offers the picture models in place of the chat models.
 */
fun ChatPresenter.togglePictureModeAction() {
    val isOn = !state.value.isPictureMode
    // A message asks for a picture or for research, never both.
    state.update { it.copy(isPictureMode = isOn, isResearchMode = it.isResearchMode && !isOn) }
    if (!isOn) return
    // Asking what the server offers also wakes it, so the first picture comes sooner.
    scope.launch {
        try {
            val models = dependencies.image.capabilities(dependencies.settingsStore.settings.value).models
            state.update { it.copy(pictureModels = models) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Log.e(ChatPresenter.TAG, "Listing the picture models failed: ${failure.javaClass.simpleName}")
        }
    }
}

/** Chooses the model new pictures are made with, and remembers it. */
fun ChatPresenter.selectPictureModelAction(model: ImageModelKind) = updateSettings { it.copy(imageModel = model) }

/**
 * Adds the user's message and answers it with a picture: a new one from its words, or its photo changed or enlarged.
 * [previous] is the picture this one is another attempt at, whose bookmark it takes with it, and which is put back if
 * the attempt fails or is stopped.
 */
internal suspend fun ChatPresenter.submitPicture(message: Message, previous: Message? = null) {
    stopDictation()
    stopSpeaking()
    val conversation = state.value.conversation
    val visit = this.visit
    // Words that carry on from the last picture, like "make it photorealistic", change that picture.
    val previousPicture = conversation.messages.lastOrNull { it.isPicture }?.images?.firstOrNull()
    val request = ImageRequestPlanner().request(message.text, message.images, previousPicture)
    val kind = when (request) {
        is ImageRequest.Create -> PictureWorkKind.CREATE
        is ImageRequest.Edit -> PictureWorkKind.CHANGE
        is ImageRequest.Enlarge -> PictureWorkKind.ENLARGE
    }
    val reply = Message(role = MessageRole.ASSISTANT, text = "", createdAt = now(), bookmarkedAt = previous?.bookmarkedAt)
    // A chat that begins with a photo and no words is still given a name.
    val title = conversation.titleAfterSending(message.text.ifEmpty { dependencies.pictureWords.title })
    val asked = conversation.copy(title = title, messages = conversation.messages + message, updatedAt = now())
    state.update {
        it.copy(
            conversation = asked.copy(messages = asked.messages + reply),
            isStreaming = true,
            pictureWork = kind,
            pictureJobsAhead = null,
            searchingFor = null,
            hasSearchFailed = false,
            followUps = emptyList(),
            memoryNotice = null,
            error = null,
        )
    }
    val startedAt = now()
    var finished: Message? = null
    try {
        val picture = dependencies.image.make(request, dependencies.settingsStore.settings.value) { showPictureProgress(conversation.id, it) }
        val jpeg = dependencies.encodePicture(picture) ?: throw ImageError.Failed("")
        val seconds = ((now() - startedAt) / 1000.0).roundToInt().coerceAtLeast(1)
        finished = reply.copy(text = dependencies.pictureWords.caption(kind, seconds), images = listOf(jpeg))
    } catch (failure: CancellationException) {
        // Stopped by the user; the empty reply is taken away below.
        throw failure
    } catch (failure: Exception) {
        Log.e(ChatPresenter.TAG, "Making a picture failed: ${failure.javaClass.simpleName}")
        state.update { it.copy(error = ErrorViewConfiguration.from(failure)) }
    } finally {
        withContext(NonCancellable) {
            finishPicture(asked, reply, finished, visit, previous)
            announceReplyFinished(reply.id)
        }
    }
}

/** Notes that the picture is waiting its turn, or that its turn has come, while it is still on its way. */
private fun ChatPresenter.showPictureProgress(id: ConversationId, progress: ImageProgress) {
    val ahead = when (progress) {
        is ImageProgress.Waiting -> progress.ahead
        ImageProgress.Working -> null
    }
    // Another conversation may have been opened, or the picture ended, since this was learned.
    state.update { if (it.conversation.id == id && it.pictureWork != null) it.copy(pictureJobsAhead = ahead) else it }
}

/**
 * Ends the making of a picture: the reply takes the picture, or is dropped if none came, and the conversation is saved.
 * Where none came of another attempt at a picture, [previous], that picture is shown again in the reply's place, with
 * the bookmark the reply was left with: it may have been taken away while the attempt was being made.
 *
 * [asked] is the conversation ending with the message that asked for the picture, and [visit] is the presenter's
 * count of conversations shown as the making began. [asked] is what is saved when another conversation has been
 * opened meanwhile, so that the message is not lost. When the same conversation has been left and opened again, it
 * was read back without the message, which is put back into it.
 */
private suspend fun ChatPresenter.finishPicture(asked: Conversation, reply: Message, finished: Message?, visit: Int, previous: Message?) {
    if (state.value.conversation.id != asked.id || visit != this.visit) {
        // The chat was left, and its saved copy still holds the picture that was asked for again.
        val marks = takeLeftBookmarks(visit, standIn = previous?.takeIf { finished == null }?.let { reply.id to it.id })
        if (state.value.conversation.id == asked.id) rejoin(asked, finished, marks) else savePictureLeft(asked, finished, marks)
        onTurnEnded()
        return
    }
    state.update { current ->
        val shown = current.conversation
        val messages = if (finished != null) {
            shown.replacingWritten(finished).messages
        } else {
            shown.messages.mapNotNull { if (it.id == reply.id) previous?.bookmarked(it.bookmarkedAt) else it }
        }
        current.copy(
            conversation = current.conversation.copy(messages = messages, updatedAt = now()),
            isStreaming = false,
            pictureWork = null,
            pictureJobsAhead = null,
        )
    }
    save(state.value.conversation)
    onTurnEnded()
}

/**
 * Saves what came of a picture asked for in a chat that is no longer the open one, with the bookmarks, [marks], it had
 * on screen as it was left. Where no picture came and the message that asked is already in the saved copy, as one
 * asked again is, along with the picture it had, that copy is left as it is but for its bookmarks.
 */
private suspend fun ChatPresenter.savePictureLeft(asked: Conversation, finished: Message?, marks: Map<MessageId, Long?>) {
    val message = asked.messages.lastOrNull()
    val stored = dependencies.conversationStore.conversation(asked.id)
    if (finished == null && stored != null && stored.messages.any { it.id == message?.id }) {
        val marked = stored.bookmarkedAs(marks)
        if (marked != stored) saveLeft(marked)
        return
    }
    saveLeft(asked.copy(messages = asked.messages + listOfNotNull(finished), updatedAt = now()).bookmarkedAs(marks))
}
