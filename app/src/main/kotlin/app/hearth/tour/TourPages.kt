package app.hearth.tour

import androidx.annotation.StringRes
import app.hearth.R

/** The themes of the welcome tour, one page each, in the order they are shown. */
enum class TourPageKind {
    /** The user's own server and models, private chats and projects. */
    SERVER,

    /** Saved prompts, personas and voice. */
    ASKING,

    /** Memory, learning from a chat, tidying, and the summary of a long chat. */
    MEMORY,

    /** Versions of a message, another model's answer, and a reply's speed and size. */
    ANSWERS,

    /** Web search, pictures and scheduled tasks. */
    MORE,

    /** Importing chats and sync. */
    DEVICES,
}

/** One page of the welcome tour: a short heading, and a few points that each say where a thing is found. */
data class TourPageViewConfiguration(val kind: TourPageKind, @StringRes val heading: Int, val points: List<Int>)

/** The pages of the welcome tour. All of the tour's wording is chosen here, so that it is changed in one place. */
object TourPages {
    val all: List<TourPageViewConfiguration> = TourPageKind.entries.map { TourPageViewConfiguration(it, heading(it), points(it)) }

    private fun heading(kind: TourPageKind): Int = when (kind) {
        TourPageKind.SERVER -> R.string.tour_server_heading
        TourPageKind.ASKING -> R.string.tour_asking_heading
        TourPageKind.MEMORY -> R.string.tour_memory_heading
        TourPageKind.ANSWERS -> R.string.tour_answers_heading
        TourPageKind.MORE -> R.string.tour_more_heading
        TourPageKind.DEVICES -> R.string.tour_devices_heading
    }

    private fun points(kind: TourPageKind): List<Int> = when (kind) {
        TourPageKind.SERVER ->
            listOf(R.string.tour_server_address, R.string.tour_server_cloud, R.string.tour_server_private, R.string.tour_server_projects)
        TourPageKind.ASKING ->
            listOf(R.string.tour_asking_prompts, R.string.tour_asking_blanks, R.string.tour_asking_personas, R.string.tour_asking_voice)
        TourPageKind.MEMORY ->
            listOf(R.string.tour_memory_facts, R.string.tour_memory_learn, R.string.tour_memory_tidy, R.string.tour_memory_summary)
        TourPageKind.ANSWERS -> listOf(R.string.tour_answers_versions, R.string.tour_answers_another_model, R.string.tour_answers_details)
        TourPageKind.MORE -> listOf(R.string.tour_more_search, R.string.tour_more_pictures, R.string.tour_more_tasks)
        // There is no watch app beside this one, so nothing is said of one.
        TourPageKind.DEVICES -> listOf(R.string.tour_devices_import, R.string.tour_devices_sync, R.string.tour_devices_again)
    }
}
