package app.hearth.domain

import kotlinx.serialization.Serializable

/**
 * The role a chat was given when a persona was chosen for it: a copy of the persona's name and instructions as they
 * then stood. The chat keeps it, and syncs it, so that it goes on behaving the same on another device and after the
 * persona is changed or deleted.
 */
@Serializable
data class ChatPersona(val name: String, val instructions: String)
