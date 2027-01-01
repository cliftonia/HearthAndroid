package app.hearth.integrations

import android.content.Context
import androidx.core.content.edit

/**
 * Whether the welcome tour has been seen on this device, kept between launches.
 *
 * It is kept apart from the settings, so that erasing everything on the device, which resets them, does not bring
 * the tour back: a device that has been erased is not a new install.
 */
class TourPreference(
    val hasSeenTour: () -> Boolean,
    /** Notes that the tour was seen, or that it is not owed, so that it does not show by itself again. */
    val markSeen: () -> Unit,
) {
    companion object {
        private const val FILE = "tour"
        private const val SEEN_KEY = "hasSeenTour"

        /** Kept in the app's own preferences, on the device only. */
        fun live(context: Context): TourPreference {
            val preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            return TourPreference(
                hasSeenTour = { preferences.getBoolean(SEEN_KEY, false) },
                markSeen = { preferences.edit { putBoolean(SEEN_KEY, true) } },
            )
        }
    }
}
