package app.hearth.shared

import app.hearth.domain.ChatError
import app.hearth.domain.CloudFailureKind
import app.hearth.domain.ImageError
import app.hearth.domain.ResearchError
import app.hearth.domain.SpeechError

/** The kinds of failure the app can put into words. */
enum class ErrorKind {
    SERVER_NOT_CONFIGURED, NO_MODEL, NO_MODELS_ON_SERVER, CONSENT_NEEDED, UNREACHABLE, SAVE_FAILED, CHANGE_FAILED, EXPORT_FAILED,
    SETTINGS_SAVE_FAILED, TASK_CHANGE_FAILED, PROJECT_SAVE_FAILED,
    SERVER,
    FILES_UNREADABLE, SPEECH_NOT_CONFIGURED, SPEECH_FAILED, DICTATION_DENIED, DICTATION_UNAVAILABLE, CAMERA_DENIED,
    CAMERA_UNAVAILABLE, FILES_UNAVAILABLE,
    PICTURE_NOT_CONFIGURED, PICTURE_NO_MODEL, PICTURE_CANNOT_CHANGE, PICTURE_CANNOT_ENLARGE, PICTURE_FAILED, PICTURE_TIMED_OUT,
    MEMORY_FULL, MEMORY_NOT_STORED, MEMORY_TIDY_NOT_SAVED,
    RESEARCH_NOT_CONFIGURED, RESEARCH_SEARCH_FAILED, RESEARCH_NOTHING_FOUND, RESEARCH_NOTHING_READABLE, RESEARCH_NOTHING_RELEVANT,
    CLOUD_NOT_SET_UP, CLOUD_KEY_REJECTED, CLOUD_LIMIT_REACHED, CLOUD_MODEL_NOT_FOUND, CLOUD_PROVIDER_TROUBLE, CLOUD_ADDRESS_REFUSED,
    CLOUD_OUT_OF_CREDIT, CLOUD_UNREACHABLE, CLOUD_KEY_UNREADABLE,
}

/**
 * What went wrong, for display. The detail is the server's own words, shown only for [ErrorKind.SERVER] and [ErrorKind.PICTURE_FAILED].
 *
 * @param isRetryOffered Whether a retry may be offered at all. It is not for a failure the banner's retry would not repeat.
 */
data class ErrorViewConfiguration(val kind: ErrorKind, val detail: String = "", val isRetryOffered: Boolean = true) {
    /** Whether trying the same thing again could help. An error that only a change of settings can fix offers no retry. */
    val canRetry: Boolean
        get() = isRetryOffered && kind in RETRYABLE

    /** The same words with no retry offered, for a failure the banner's retry would not repeat. */
    val withoutRetry: ErrorViewConfiguration
        get() = copy(isRetryOffered = false)

    /** Whether the failure was in making a picture, and is headed so. */
    val isAboutPicture: Boolean get() = kind.name.startsWith("PICTURE_")

    /** Whether the failure was in researching a question, and is headed so. */
    val isAboutResearch: Boolean get() = kind.name.startsWith("RESEARCH_")

    companion object {
        /** The failures that the same thing tried again might not meet. */
        private val RETRYABLE = setOf(
            ErrorKind.NO_MODELS_ON_SERVER,
            ErrorKind.SERVER, ErrorKind.UNREACHABLE, ErrorKind.SERVER_NOT_CONFIGURED, ErrorKind.PICTURE_FAILED, ErrorKind.PICTURE_TIMED_OUT,
            ErrorKind.RESEARCH_SEARCH_FAILED, ErrorKind.RESEARCH_NOTHING_FOUND, ErrorKind.RESEARCH_NOTHING_READABLE, ErrorKind.RESEARCH_NOTHING_RELEVANT,
            // Of a cloud provider's failures, only those that may pass: a key or an address is put right in the settings.
            ErrorKind.CLOUD_LIMIT_REACHED, ErrorKind.CLOUD_OUT_OF_CREDIT,
            ErrorKind.CLOUD_PROVIDER_TROUBLE, ErrorKind.CLOUD_UNREACHABLE, ErrorKind.CLOUD_KEY_UNREADABLE,
        )

        /** Sorts a failure into a kind. One the app does not know is shown in its own words, cut short. */
        fun from(error: Throwable): ErrorViewConfiguration = when (error) {
            is ChatError.ServerNotConfigured -> ErrorViewConfiguration(ErrorKind.SERVER_NOT_CONFIGURED)
            is ChatError.NoModelSelected -> ErrorViewConfiguration(ErrorKind.NO_MODEL)
            is ChatError.ConsentNeeded -> ErrorViewConfiguration(ErrorKind.CONSENT_NEEDED)
            is ChatError.Unreachable -> ErrorViewConfiguration(ErrorKind.UNREACHABLE)
            is ChatError.Server -> ErrorViewConfiguration(ErrorKind.SERVER, error.detail.take(300))
            is ChatError.Cloud -> ErrorViewConfiguration(cloudKind(error.kind))
            is SpeechError.ServerNotConfigured -> ErrorViewConfiguration(ErrorKind.SPEECH_NOT_CONFIGURED)
            is ImageError.ServerNotConfigured -> ErrorViewConfiguration(ErrorKind.PICTURE_NOT_CONFIGURED)
            is ImageError.NoModel -> ErrorViewConfiguration(ErrorKind.PICTURE_NO_MODEL)
            is ImageError.CannotEdit -> ErrorViewConfiguration(ErrorKind.PICTURE_CANNOT_CHANGE)
            is ImageError.CannotEnlarge -> ErrorViewConfiguration(ErrorKind.PICTURE_CANNOT_ENLARGE)
            is ImageError.Failed -> ErrorViewConfiguration(ErrorKind.PICTURE_FAILED, error.detail.take(300))
            is ImageError.TimedOut -> ErrorViewConfiguration(ErrorKind.PICTURE_TIMED_OUT)
            is ResearchError.SearchNotConfigured -> ErrorViewConfiguration(ErrorKind.RESEARCH_NOT_CONFIGURED)
            is ResearchError.SearchFailed -> ErrorViewConfiguration(ErrorKind.RESEARCH_SEARCH_FAILED)
            is ResearchError.NothingFound -> ErrorViewConfiguration(ErrorKind.RESEARCH_NOTHING_FOUND)
            is ResearchError.NothingReadable -> ErrorViewConfiguration(ErrorKind.RESEARCH_NOTHING_READABLE)
            is ResearchError.NothingRelevant -> ErrorViewConfiguration(ErrorKind.RESEARCH_NOTHING_RELEVANT)
            else -> ErrorViewConfiguration(ErrorKind.SERVER, error.message.orEmpty().take(300))
        }

        /** The kind a cloud provider's failure is put into words as. */
        fun cloudKind(failure: CloudFailureKind): ErrorKind = when (failure) {
            CloudFailureKind.NOT_SET_UP -> ErrorKind.CLOUD_NOT_SET_UP
            CloudFailureKind.KEY_REJECTED -> ErrorKind.CLOUD_KEY_REJECTED
            CloudFailureKind.LIMIT_REACHED -> ErrorKind.CLOUD_LIMIT_REACHED
            CloudFailureKind.OUT_OF_CREDIT -> ErrorKind.CLOUD_OUT_OF_CREDIT
            CloudFailureKind.MODEL_NOT_FOUND -> ErrorKind.CLOUD_MODEL_NOT_FOUND
            CloudFailureKind.PROVIDER_TROUBLE -> ErrorKind.CLOUD_PROVIDER_TROUBLE
            CloudFailureKind.ADDRESS_REFUSED -> ErrorKind.CLOUD_ADDRESS_REFUSED
            CloudFailureKind.UNREACHABLE -> ErrorKind.CLOUD_UNREACHABLE
            CloudFailureKind.KEY_UNREADABLE -> ErrorKind.CLOUD_KEY_UNREADABLE
        }
    }
}
