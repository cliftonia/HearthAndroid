package app.hearth.domain

import app.hearth.data.hearthJson
import java.io.File
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** Where what is remembered about the user is kept between launches, read and written whole. */
typealias MemoryDataProvider = ListDataProvider<Memory>

/** Whether any memory in the saved text has no identifier for sync yet. */
private fun lacksSyncId(text: String): Boolean =
    hearthJson.parseToJsonElement(text).jsonArray.any { "syncId" !in it.jsonObject }

/**
 * Memories kept as one JSON file, on the device only.
 *
 * Memories saved before sync are each given a new `syncId` as they are read; it is written back at once, so that the
 * next launch reads the same one.
 */
fun ListDataProvider.Companion.memories(directory: File): MemoryDataProvider =
    jsonFile(File(directory, "Memory"), "memories.json", Memory.serializer(), needsRewrite = ::lacksSyncId)
