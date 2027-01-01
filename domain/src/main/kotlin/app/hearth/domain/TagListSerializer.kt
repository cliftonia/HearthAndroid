package app.hearth.domain

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads and writes a chat's tags in its saved file. They are written as they stand, and whatever is read is made to
 * the rule ([TagRule.cleaned]), so a file written by hand or by a later version never gives a chat tags it may not
 * carry. Anything in the list that is not text is passed over, and anything that is not a list reads as no tags:
 * a chat is not lost for its tags.
 */
internal object TagListSerializer : KSerializer<List<String>> {
    private val list = ListSerializer(String.serializer())
    override val descriptor: SerialDescriptor = list.descriptor

    override fun serialize(encoder: Encoder, value: List<String>) = list.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<String> {
        val read = if (decoder is JsonDecoder) {
            decoder.decodeJsonElement().texts()
        } else {
            list.deserialize(decoder)
        }
        return TagRule.cleaned(read)
    }
}

/** The texts of a JSON list, whatever else it holds; none if this is not a list. */
internal fun JsonElement?.texts(): List<String> =
    (this as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { text -> text.isString }?.content }.orEmpty()
