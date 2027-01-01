package app.hearth.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.domain.ChatModel
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.CloudProviderStore
import app.hearth.domain.ModelGroup
import app.hearth.domain.ModelGrouper
import app.hearth.domain.ModelId
import app.hearth.domain.ModelName
import app.hearth.domain.ModelNamer
import app.hearth.domain.ServerSettings

// What the models and the places they are found are called wherever a model is chosen: the model picker, the menu
// that asks another model, and a persona's preferred model.

/** The provider's name as it is shown. The custom provider goes by the name the user gave it, once it has one. */
@Composable
fun CloudProviderKind.title(custom: String?): String = when (this) {
    CloudProviderKind.OPENAI -> stringResource(R.string.cloud_provider_openai)
    CloudProviderKind.GEMINI -> stringResource(R.string.cloud_provider_gemini)
    CloudProviderKind.OPENROUTER -> stringResource(R.string.cloud_provider_openrouter)
    CloudProviderKind.ANTHROPIC -> stringResource(R.string.cloud_provider_anthropic)
    CloudProviderKind.CUSTOM -> custom?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.cloud_provider_custom)
}

/** What a picker calls the group of models from this source. */
@Composable
fun ModelGroup.Source.title(custom: String?): String = when (this) {
    ModelGroup.Source.Local -> stringResource(R.string.chat_local_models)
    ModelGroup.Source.ServerCloud -> stringResource(R.string.chat_cloud_models)
    is ModelGroup.Source.Provider -> kind.title(custom)
}

/** The model's name, followed by where it is found when another source has a model of the same name. */
@Composable
fun ModelName.label(custom: String?): String = source?.let { stringResource(R.string.model_label_with_source, name, it.title(custom)) } ?: name

/** One group of a picker: what it is called, and its models. */
data class TitledModelGroup(val title: String, val models: List<ChatModel>)

/**
 * The models as a picker lists them: those on the server, those the server passes on to the cloud, then one group for
 * each cloud provider, each under its heading. A group with none is left out.
 */
@Composable
fun titledModelGroups(models: List<ChatModel>, custom: String?): List<TitledModelGroup> =
    ModelGrouper.groups(models).map { TitledModelGroup(it.source.title(custom), it.models) }

/** What each model is called in a list of these models, by its identifier. */
@Composable
fun modelLabels(models: List<ChatModel>, custom: String?): Map<ModelId, String> = ModelNamer.names(models).mapValues { it.value.label(custom) }

/** The name the user gave the custom provider, kept in step as it changes; `null` while it is not set up. */
@Composable
fun customProviderName(cloud: CloudProviderStore): String? {
    val custom by cloud.custom.collectAsStateWithLifecycle()
    return custom?.name
}

/** Whether there is anything to chat with: a chat server, or a cloud provider that is set up. Kept in step as either changes. */
@Composable
fun isServerConfigured(settings: ServerSettings, cloud: CloudProviderStore): Boolean {
    val statuses by cloud.statuses.collectAsStateWithLifecycle()
    val custom by cloud.custom.collectAsStateWithLifecycle()
    return settings.ollamaUrl != null || CloudProviderKind.entries.any { CloudProviderStore.isSetUp(it, statuses[it], custom) }
}
