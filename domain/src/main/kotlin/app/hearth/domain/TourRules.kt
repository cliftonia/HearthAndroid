package app.hearth.domain

/** What is done about the welcome tour once the saved chats have been read. */
enum class TourDecisionKind {
    /** The tour is shown. */
    SHOW,

    /** The tour is not shown and is noted as seen: the app was in use before there was a tour. */
    MARK_SEEN,

    /** Nothing is shown and nothing is noted. */
    LEAVE,
}

/**
 * Decides whether the welcome tour shows as the app opens.
 *
 * A new install is one with no note that the tour was seen and no saved chats. Someone who has chats already is
 * updating the app, and is not interrupted: the tour is noted as seen for them.
 */
object TourRules {
    /**
     * What to do once the saved chats have been read.
     *
     * @param isSuppressed Whether the tour stays away and nothing about it is saved, as while pictures of the app
     *   are taken with its sample data.
     */
    fun decision(isSuppressed: Boolean, hasSeenTour: Boolean, hasConversations: Boolean): TourDecisionKind = when {
        isSuppressed || hasSeenTour -> TourDecisionKind.LEAVE
        hasConversations -> TourDecisionKind.MARK_SEEN
        else -> TourDecisionKind.SHOW
    }
}
