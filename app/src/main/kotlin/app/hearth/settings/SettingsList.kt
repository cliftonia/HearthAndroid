package app.hearth.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.BuildConfig
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthPageRow
import app.hearth.designsystem.HearthSwitchRow
import app.hearth.designsystem.HearthSegmentedChoice
import app.hearth.designsystem.HearthTheme
import app.hearth.shared.withoutHeldMemory
import app.hearth.domain.Appearance
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.CloudProviderStore
import app.hearth.domain.ServerSettings
import app.hearth.integrations.hasVibrator
import app.hearth.shared.UnlockMethodKind
import app.hearth.shared.shortName

/**
 * The list of settings: who the user is, then a group for chats, voice and pictures, notifications, appearance and
 * privacy, and the servers and sync, and last the way to erase everything. A row that leads to a page says how things
 * stand there.
 */
@Composable
internal fun SettingsList(
    settings: ServerSettings,
    avatar: ImageBitmap?,
    presenter: SettingsPresenter,
    authenticate: (onResult: (Boolean) -> Unit) -> Unit,
    unlockMethod: UnlockMethodKind,
) {
    ProfileCard(settings.profile, avatar, presenter)
    HearthCard { HearthPageRow(stringResource(R.string.tour_settings_row), stringResource(R.string.tour_settings_row_detail), presenter::tourAction) }
    ChatsGroup(settings, presenter)
    HearthCard(stringResource(R.string.settings_group_voice_pictures)) {
        val voice = voiceRowStatus(settings)
        HearthPageRow(stringResource(R.string.settings_voice), voiceRowWords(voice), presenter::voiceAction, enabled = voice != VoiceRowStatus.NeedsServer)
        HorizontalDivider(color = HearthTheme.colors.line)
        val picture = pictureRowStatus(settings)?.shortName() ?: stringResource(R.string.picture_model_automatic)
        HearthPageRow(stringResource(R.string.picture_section), picture, presenter::picturesAction)
    }
    HearthCard(stringResource(R.string.notifications_title)) {
        val isAllowed by presenter.notificationsAllowed.collectAsStateWithLifecycle()
        val blocked by presenter.blockedNotifications.collectAsStateWithLifecycle()
        // The phone's settings may have changed while the app was away; the row says what will really happen.
        LaunchedEffect(Unit) { presenter.refreshNotificationPermissionAction() }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { presenter.refreshNotificationPermissionAction() }
        val status = notificationsRowStatus(settings, isAllowed, blocked)
        HearthPageRow(stringResource(R.string.notifications_title), notificationsRowWords(status), presenter::notificationsAction)
    }
    AppearanceGroup(settings, presenter, authenticate, unlockMethod)
    ServersGroup(presenter)
    ImportSection(presenter.chatImporter)
    EraseSection(presenter)
}

/** Memory, the saved prompts, the personas, follow-up questions, web search, search by meaning and the scheduled tasks. */
@Composable
private fun ChatsGroup(settings: ServerSettings, presenter: SettingsPresenter) {
    val savedMemories by presenter.memories.collectAsStateWithLifecycle()
    val heldDelete by presenter.heldDelete.collectAsStateWithLifecycle()
    val memories = savedMemories.withoutHeldMemory(heldDelete)
    val prompts by presenter.promptEditor.items.collectAsStateWithLifecycle()
    val personas by presenter.personaEditor.items.collectAsStateWithLifecycle()
    val tasks by presenter.tasks.collectAsStateWithLifecycle()
    val sync by presenter.syncSettings.collectAsStateWithLifecycle()
    HearthCard(stringResource(R.string.settings_group_chats)) {
        HearthPageRow(stringResource(R.string.memory_title), memoryRowWords(memoryRowStatus(settings, memories.size)), presenter::memoryAction)
        RowDivider()
        HearthPageRow(stringResource(R.string.prompts_title), savedCountWords(prompts.size), presenter::promptsAction)
        RowDivider()
        HearthPageRow(stringResource(R.string.personas_title), savedCountWords(personas.size), presenter::personasAction)
        RowDivider()
        HearthSwitchRow(
            stringResource(R.string.settings_follow_ups),
            settings.isFollowUpsEnabled,
            detail = stringResource(R.string.profile_follow_ups_footer),
        ) { isOn ->
            presenter.updateAction { it.copy(isFollowUpsEnabled = isOn) }
        }
        RowDivider()
        val search = stringResource(if (settings.isPageReadingEnabled) R.string.settings_search_full_pages else R.string.settings_search_snippets)
        HearthPageRow(stringResource(R.string.composer_search), search, presenter::webSearchAction)
        RowDivider()
        val read by presenter.meaningIndexProgress.collectAsStateWithLifecycle()
        val meaning = meaningSearchRowWords(meaningSearchRowStatus(settings, read))
        HearthPageRow(stringResource(R.string.meaning_search_title), meaning, presenter::meaningSearchAction)
        RowDivider()
        HearthPageRow(stringResource(R.string.tasks_title), tasksRowWords(tasksRowStatus(tasks, sync.canSync)), presenter::tasksAction)
    }
}

/** The theme, the haptics switch where there is anything to tap with, and the app lock. */
@Composable
private fun AppearanceGroup(
    settings: ServerSettings,
    presenter: SettingsPresenter,
    authenticate: (onResult: (Boolean) -> Unit) -> Unit,
    unlockMethod: UnlockMethodKind,
) {
    val context = LocalContext.current
    val canVibrate = remember(context) { hasVibrator(context) }
    HearthCard(stringResource(R.string.settings_group_appearance_privacy)) {
        ThemeRow(settings, presenter)
        if (canVibrate) {
            RowDivider()
            HearthSwitchRow(stringResource(R.string.haptics_title), settings.isHapticsEnabled, detail = stringResource(R.string.haptics_footer)) { isOn ->
                presenter.updateAction { it.copy(isHapticsEnabled = isOn) }
            }
        }
        RowDivider()
        // With nothing set up to confirm anyone the lock cannot be turned on, though one already on can be turned off.
        val canLock = unlockMethod != UnlockMethodKind.NONE || settings.isLockEnabled
        val detail = stringResource(
            if (unlockMethod == UnlockMethodKind.NONE) R.string.settings_require_unlock_none else R.string.settings_require_unlock_footer,
        )
        HearthSwitchRow(requireUnlockWords(unlockMethod), settings.isLockEnabled, detail = detail, enabled = canLock) { isOn ->
            presenter.lockAction(isOn, authenticate)
        }
        if (BuildConfig.PRIVACY_POLICY_URL.isNotEmpty()) {
            val uriHandler = LocalUriHandler.current
            RowDivider()
            HearthPageRow(stringResource(R.string.settings_privacy_policy), stringResource(R.string.settings_privacy_policy_status), {
                runCatching { uriHandler.openUri(BuildConfig.PRIVACY_POLICY_URL) }
            })
        }
    }
}

/** Light, dark, or whichever the phone is using. */
@Composable
private fun ThemeRow(settings: ServerSettings, presenter: SettingsPresenter) {
    val titles = mapOf(
        Appearance.SYSTEM to R.string.settings_theme_system,
        Appearance.LIGHT to R.string.settings_theme_light,
        Appearance.DARK to R.string.settings_theme_dark,
    )
    Column {
        Text(stringResource(R.string.settings_theme), color = HearthTheme.colors.ink, style = HearthTheme.type.subhead)
        HearthSegmentedChoice(Appearance.entries.map { it to stringResource(titles.getValue(it)) }, settings.appearance) { appearance ->
            presenter.updateAction { it.copy(appearance = appearance) }
        }
    }
}

/** The servers, the cloud providers and sync. */
@Composable
private fun ServersGroup(presenter: SettingsPresenter) {
    val test by presenter.connectionTest.collectAsStateWithLifecycle()
    val reachability by presenter.reachability.collectAsStateWithLifecycle()
    val models by presenter.models.collectAsStateWithLifecycle()
    val sync by presenter.syncSettings.collectAsStateWithLifecycle()
    val lastSyncedAt by presenter.lastSyncedAt.collectAsStateWithLifecycle()
    val providers by presenter.cloudProviderStore.statuses.collectAsStateWithLifecycle()
    val customProvider by presenter.cloudProviderStore.custom.collectAsStateWithLifecycle()
    HearthCard(stringResource(R.string.settings_group_servers_sync)) {
        HearthPageRow(stringResource(R.string.settings_servers), serversRowWords(serversRowStatus(test, reachability, models.size)), presenter::serversAction)
        RowDivider()
        val setUp = CloudProviderKind.entries.count { CloudProviderStore.isSetUp(it, providers[it], customProvider) }
        val providersWords = if (setUp == 0) stringResource(R.string.cloud_providers_none) else stringResource(R.string.cloud_providers_count, setUp)
        HearthPageRow(stringResource(R.string.cloud_providers), providersWords, presenter::cloudProvidersAction)
        RowDivider()
        HearthPageRow(stringResource(R.string.sync_title), syncRowWords(syncRowStatus(sync, lastSyncedAt)), presenter::syncAction)
    }
}

@Composable
private fun RowDivider() = HorizontalDivider(color = HearthTheme.colors.line)

/** How many of a list of named things are saved: "3 saved", or "None". */
@Composable
private fun savedCountWords(count: Int): String =
    if (count == 0) stringResource(R.string.saved_list_none) else pluralStringResource(R.plurals.saved_list_count, count, count)

@Composable
private fun memoryRowWords(status: MemoryRowStatus): String = when (status) {
    MemoryRowStatus.Off -> stringResource(R.string.settings_off)
    is MemoryRowStatus.On -> if (status.count == 0) {
        stringResource(R.string.settings_on)
    } else {
        pluralStringResource(R.plurals.memory_on_count, status.count, status.count)
    }
}

@Composable
private fun meaningSearchRowWords(status: MeaningSearchRowStatus): String = when (status) {
    MeaningSearchRowStatus.Off -> stringResource(R.string.settings_off)
    MeaningSearchRowStatus.NeedsModel -> stringResource(R.string.meaning_search_needs_model)
    is MeaningSearchRowStatus.On -> stringResource(R.string.meaning_search_on, meaningIndexLine(status.progress))
}

@Composable
private fun tasksRowWords(status: TasksRowStatus): String = when (status) {
    TasksRowStatus.NeedsSync -> stringResource(R.string.tasks_status_needs_sync)
    TasksRowStatus.None -> stringResource(R.string.tasks_none)
    is TasksRowStatus.Active -> pluralStringResource(R.plurals.tasks_active, status.count, status.count)
}

@Composable
private fun voiceRowWords(status: VoiceRowStatus): String = when (status) {
    VoiceRowStatus.NeedsServer -> stringResource(R.string.settings_voice_needs_server)
    is VoiceRowStatus.Chosen -> if (status.readsAloud) stringResource(R.string.settings_voice_reads_aloud, status.voice) else status.voice
}

@Composable
private fun notificationsRowWords(status: NotificationsRowStatus): String = when (status) {
    NotificationsRowStatus.OFF -> stringResource(R.string.settings_off)
    NotificationsRowStatus.REPLIES -> stringResource(R.string.notifications_replies)
    NotificationsRowStatus.TASKS -> stringResource(R.string.notifications_tasks)
    NotificationsRowStatus.REPLIES_AND_TASKS -> stringResource(R.string.notifications_replies_and_tasks)
    NotificationsRowStatus.BLOCKED -> stringResource(R.string.notifications_blocked)
}

@Composable
private fun serversRowWords(status: ServersRowStatus): String = when (status) {
    ServersRowStatus.Checking -> stringResource(R.string.settings_checking)
    is ServersRowStatus.Connected -> pluralStringResource(R.plurals.drawer_connected, status.modelCount, status.modelCount)
    ServersRowStatus.NotConnected -> stringResource(R.string.settings_servers_not_connected)
    ServersRowStatus.NotChecked -> stringResource(R.string.settings_servers_not_checked)
}

@Composable
private fun syncRowWords(status: SyncRowStatus): String = when (status) {
    SyncRowStatus.Off -> stringResource(R.string.settings_off)
    is SyncRowStatus.On -> status.lastSyncedAt?.let { at ->
        val now = System.currentTimeMillis()
        // Under a minute ago is "just now", not "0 min. ago".
        val ago = if (now - at < DateUtils.MINUTE_IN_MILLIS) {
            stringResource(R.string.sync_just_now)
        } else {
            DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        }
        stringResource(R.string.sync_on_synced, ago)
    } ?: stringResource(R.string.settings_on)
}

/** The lock's switch, named for what the phone will ask for. */
@Composable
internal fun requireUnlockWords(method: UnlockMethodKind): String = stringResource(
    when (method) {
        UnlockMethodKind.BIOMETRIC -> R.string.settings_require_unlock_biometric
        UnlockMethodKind.SCREEN_LOCK, UnlockMethodKind.NONE -> R.string.settings_require_unlock_screen_lock
    },
)
