package app.hearth.data

import kotlinx.serialization.Serializable

/** A request to `/api/embed`: the texts a model is to make vectors of, for comparing what texts mean. */
@Serializable
data class OllamaEmbedRequestDto(val model: String, val input: List<String>)

/** The answer to `/api/embed`: one vector for each text sent, in their order. */
@Serializable
data class OllamaEmbedResponseDto(val embeddings: List<List<Float>>)
