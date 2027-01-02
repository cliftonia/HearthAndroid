package app.hearth.integrations

import android.content.Context
import androidx.core.content.edit
import app.hearth.domain.CloudConsent

/** Whom the user has agreed to have chats sent to, kept on this phone only. */
fun cloudConsent(context: Context): CloudConsent {
    val preferences = context.getSharedPreferences("cloud-consent", Context.MODE_PRIVATE)
    return CloudConsent(
        read = { preferences.getStringSet("given", null).orEmpty() },
        write = { names -> preferences.edit { putStringSet("given", names) } },
    )
}
