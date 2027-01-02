# Architecture

Hearth for Android is three Gradle modules. Each sees only the one below it, and the app has no injection
framework, no navigation library and no `ViewModel` classes from the platform: a coordinator, presenters and
plain Compose.

## Modules

```
app  ──▶  domain  ──▶  data
```

| Module | Kind | Holds | May import |
|---|---|---|---|
| `:app` | Android application | The coordinator, presenters, Compose screens, the design system, the phone's own services | `domain` |
| `:domain` | Plain Kotlin | Models, interactors, stores, data providers, transformers | `data` |
| `:data` | Plain Kotlin | HTTP services, DTOs, the file store | nothing of ours |

`domain` depends on `data` with `implementation`, not `api`, so the app cannot name a service or a DTO even
by accident. What the app needs from the outside world it gets as a **data provider**: a small class whose
properties are functions.

`domain` and `data` have no Android in them, which is why their tests run on the JVM alone.

## Where things live

```
app/src/main/kotlin/app/hearth/
├── MainActivity.kt          The one window: lock or screens, fingerprint prompt, shortcut, what other apps share
├── HearthApplication.kt     Holds the coordinator for the life of the process
├── AppCoordinator.kt        Owns the presenters; decides which screen shows (with AppCoordinatorPresenters.kt, which builds them, and AppCoordinatorWindow.kt, which follows the window)
├── AppDependencies.kt       Builds the stores, interactors and providers, once
├── RootView.kt              Drawer or two columns, which screen is drawn (with RootViewBack.kt, what the back button does)
├── chat/                    The conversation: presenter, view model, screen, composer, the plus button's menu, hold to talk, greeting, messages, code blocks, pictures, research, the canvas's cards
├── canvas/                  The canvas: presenter, view model, screen, the code view, the web view and its guard, the wide layout
├── drawer/                  The chat list: presenter, projects, sections, folds, rows, searching the chats and what was found, floating buttons
├── project/                 The editor that makes, edits and deletes a project: presenter, view model, full-screen dialog
├── projectpicker/           The sheet that files a chat in a project: presenter, view model, sheet
├── settings/                Settings: presenter, screen, the list and what each row says, one file per page (profile, memory, web search, scheduled tasks, voice, pictures, notifications, servers, cloud providers, sync)
├── sync/                    When to sync (`SyncScheduler`), sync as the app lives with it (`AppSync`), the background job (`BackgroundSync`), task notifications, and the hooks sync is given into the chat
├── voice/                   The voice conversation: presenter (and its camera), view model, screen, controls, the camera's card and its layout
├── lock/                    The lock: presenter, screen
├── designsystem/            Colours, type, spacing, shapes, sizes, shared components and haptics
├── shared/                  The little that more than one feature needs and is not styling: undoing a delete, the discard question, errors, sharing
├── widget/                  The home screen widgets
└── integrations/            Wrappers round the platform: speech recogniser, media player, camera, files, saved pictures, profile photo, notifications, the keystore seal of the hub token, of the cloud usage key and of each cloud provider's key, what the phone can unlock with, whether it can vibrate, a chat's file and the web view that prints it

domain/src/main/kotlin/app/hearth/domain/
├── Conversation.kt, Message.kt, Project.kt, ScheduledTask.kt, UserProfile.kt, ReplyVersion.kt, ImageModel.kt, VoiceCamera.kt, …   Models, one concept a file
├── ChatInteractor.kt, ResearchInteractor.kt, SpeechInteractor.kt, ImageInteractor.kt, ProjectInteractor.kt, EraseInteractor.kt, SyncInteractor.kt   Business logic
├── ConversationStore.kt, ProjectStore.kt, MemoryStore.kt, TaskStore.kt, ProfileStore.kt, ModelStore.kt, SettingsStore.kt, SyncStore.kt, CloudUsageStore.kt   Shared state
├── CloudProvider.kt, ModelAddress.kt, ChatTransport.kt, ChatTransportOpenAi.kt, ChatTransportOpenAiResponses.kt, ChatTransportAnthropic.kt, CloudTools.kt, CloudEffort.kt, CloudProviderDataProvider.kt, CloudProviderStore.kt   Cloud providers: the kinds, a model's address, the transports, the keys, how each stands
├── ModelFallbackRule.kt, SideRequestRule.kt, ModelGrouper.kt, ModelNamer.kt        Which model stands in, who answers the short requests, how models are grouped and named
├── SavedDataLoader.kt                                                             Reads the chats, projects, memories and tasks at launch
├── Sync.kt, SyncJournal.kt, SyncMapping.kt, SyncPlanner.kt, SyncDataProvider.kt    Sync: its models, the journal, the wire mapping, the decisions
├── ChatDataProvider.kt, ProjectDataProvider.kt, ProfilePhotoProvider.kt, NotificationProvider.kt, CameraProvider.kt, …   The seams to the outside
├── GreetingPlanner.kt, ReplyNotificationPlanner.kt, TaskNotificationPlanner.kt    Small decisions, kept pure
├── Research.kt, ResearchQueryParser.kt, ResearchSourceSelector.kt, ResearchPromptBuilder.kt, ResearchCitationTransformer.kt   Research: its models and pure steps
├── Canvas.kt, CanvasExtractor.kt, CanvasVersionMatcher.kt, CanvasWebPolicy.kt      The canvas: its models and pure decisions
├── ConversationTitle.kt, TextLimit.kt                                              Titles (first message, renamed, from the model), and cutting text to a limit
├── MessageVersions.kt, MessageBranch.kt, ReplyComparison.kt                        The versions an edit leaves behind, and comparing the attempts at a reply
├── ChatCompactor.kt, ChatInteractorSummary.kt, PromptBuilderSummary.kt             Summarising the older turns of a long chat: when, where the cut falls, and the prompt
├── ReplyStatistics.kt, ReplyStatisticsFormatter.kt                                 How fast and how long a reply was, and what of it is worth showing
├── ReplyJoiner.kt                                                                 Keeps the parts of a reply written round a search or a memory change apart
├── ChatSearchInteractor.kt, ChatSearchIndex.kt, ChatSearchWords.kt, ChatSearchSnippet.kt, TextFolding.kt, WordRanking.kt   Searching the chats: reading them once, the words, the ranking, the line shown
├── MeaningSearchStore.kt, MeaningSearchInteractor.kt, MeaningSearchInteractorReading.kt, MeaningIndex.kt, MeaningIndexFile.kt, EmbeddingModelRule.kt, MeaningSearchDataProvider.kt   Searching the chats by meaning: when they are read, the reading, the index and its file, which models may make it
├── ProjectDocument.kt, ProjectDocumentProvider.kt, ProjectStoreFiles.kt, ProjectFilesProvider.kt, FileTextReader.kt, DocumentPages.kt, PassageIndex.kt, PassageIndexFile.kt, MeaningSearchInteractorDocuments.kt, MeaningSearchStoreDocuments.kt, ChatInteractorProjectFiles.kt, DocumentCitations.kt, SyncInteractorProjects.kt   A project's reference files: their texts, passages, the passage index, what a turn is given and what a reply cited
└── PromptBuilder.kt, PromptBuilderProject.kt, PassageFinder.kt, MarkdownTransformer.kt, MarkdownPlainText.kt, CodeHighlighter.kt, …   Pure text work

data/src/main/kotlin/app/hearth/data/
├── OllamaService.kt, SearchService.kt, SpeechService.kt, ImageService.kt, …       One service per server
├── OllamaDtos.kt, OllamaTools.kt, ComfyDtos.kt, ImageGraph.kt, SyncDtos.kt         What goes over the wire
├── OpenAiChatService.kt, AnthropicService.kt, OpenAiChatDtos.kt, OpenAiResponsesDtos.kt, AnthropicDtos.kt   The cloud providers: their three kinds of request and answer
├── ApiKey.kt, ChatEndpoint.kt, CloudHttp.kt, CloudAddressPolicy.kt                 A provider's key, where it is sent, the client it is sent with, and where plain HTTP may go
├── SyncService.kt, SyncWire.kt, WireTime.kt                                        The hub: its requests, raw JSON and unknown fields, its times
└── FileStoreService.kt, HearthHttp.kt, HearthJson.kt, PageAddressPolicy.kt         Plumbing
```

A directory is always its package. A feature package never imports another feature package; what two
features share goes in `shared` (if it is behaviour) or `designsystem` (if it is how something looks).
The top-level package is the only place that knows every feature.

## The pattern: screen, presenter, coordinator

This mirrors the iPhone app, so that a change in one can be read across to the other.

**View model.** An immutable `data class` holding everything a screen shows (`ChatViewModel`,
`VoiceViewModel`). It has no behaviour beyond the odd derived property.

**Presenter.** A plain class, one per screen. It exposes its view model as a `StateFlow`, and its methods are
the things a user can do, each named for the intent and ending in `Action` (`sendAction`, `renameAction`).
A presenter never navigates and never talks to another presenter. When the user asks for something that is
not its own to do, it tells its **delegate**:

```kotlin
interface DrawerPresenterDelegate {
    fun drawerPresenterDidSelect(id: ConversationId)
    fun drawerPresenterDidRequestNewChat(projectId: ProjectId?)
    …
}
```

Not every presenter needs a view model of its own. `SettingsPresenter` passes the stores' flows straight
through beside a few small ones, and `LockPresenter` is a single `Boolean`.

**Screen.** A composable that takes the presenter, collects its state with `collectAsStateWithLifecycle()` and
calls its actions. Screens hold only view-local state: whether a menu is open, what is typed in a dialog.
A screen-level composable ends in `Screen`; a part of one ends in `Section`, `Card`, `Row`, `Menu` and so on.

**Pages inside a screen.** The settings are a list of rows in groups (Chats, Voice & pictures, Notifications,
Appearance & privacy, Servers & sync), most of which lead to a page of their own: the profile, memory, web search,
the scheduled tasks and the task editor they lead to, voice, pictures, notifications, servers and sync. Which
is showing is the settings presenter's own state (`page`), not the coordinator's: nothing outside the settings
cares, and the back button asks the presenter, which steps back a page before it leaves. Each row says how things
stand on its page ("On · 12 saved", "Connected · 14 models"); what it says is worked out by plain functions in
`SettingsRows.kt` from the stores' values, and only put into words by the list, so it is tested without drawing.
Leaving a page is where typing is taken to have ended: the sync page keeps the hub address typed, and the servers
page tests the chat server if its address changed, rather than at every key. The voice row is shown but cannot be
tapped while there is no speech server. The composer's **Schedule a task** opens the task editor over a new draft
asking what is written in the composer (or, without sync, the tasks page, which says why); leaving either goes
straight back to the chat.

**The lock** is asked for when the app is unlocked and when the lock is turned on, never when it is turned off:
whoever sees the switch has unlocked the app already (`lockAction`, as on the iPhone). The switch and the lock
screen's button are named for what the phone has set up (`UnlockMethodKind`, from `BiometricManager` and the
keyguard): a fingerprint or a face (Android cannot reliably say which) with the screen lock, or the screen lock alone.
With nothing set up the lock cannot be turned on.

**Coordinator.** `AppCoordinator` creates every presenter, implements every delegate, and holds the navigation
state: which `Screen` is showing, whether the drawer is open, and which project sheet is up, if either. It is also
told by the window whether the app is in front of the user, which the chat asks before it announces a reply. A delegate call usually becomes
one line there: change the screen, or call the presenter that must act.

```kotlin
override fun drawerPresenterDidSelect(id: ConversationId) {
    chat.selectConversationAction(id)
    drawerState.value = false
}
```

The coordinator lives in `HearthApplication`, not the activity, and runs on its own coroutine scope. That is
what lets a reply keep streaming while the phone is rotated or the app is in the background.

**Large presenters are split by concern.** `ChatPresenter` keeps its core in one file and its other actions as
extension functions in the files beside it (`ChatPresenterReplies.kt`, `ChatPresenterPictures.kt`, `ChatPresenterResearch.kt`,
`ChatPresenterAttachments.kt`, `ChatPresenterEditing.kt`, `ChatPresenterVersions.kt`, `ChatPresenterCompare.kt`, `ChatPresenterBookmarks.kt`, `ChatPresenterJump.kt`, `ChatPresenterSummary.kt`, `ChatPresenterDictation.kt`, `ChatPresenterNarration.kt`,
`ChatPresenterNotifications.kt`, `ChatPresenterCanvas.kt`, `ChatPresenterMenu.kt`, `ChatPresenterSync.kt`), and `SettingsPresenter` does the same for its pages
(`SettingsPresenterPages.kt`, `SettingsPresenterProfile.kt`, `SettingsPresenterNotifications.kt`, `SettingsPresenterSync.kt`, `SettingsPresenterTasks.kt`), `VoicePresenter` for its camera
(`VoicePresenterCamera.kt`), and `DrawerPresenter` for its search (`DrawerPresenterSearch.kt`). The state they share is
`internal` for that reason.

## Below the presenters

**Interactors** (`ChatInteractor`, `ResearchInteractor`, `SpeechInteractor`, `ImageInteractor`, `ProjectInteractor`, `EraseInteractor`, `SyncInteractor`) are concrete classes that carry out a piece of business
logic from the providers, or the stores, they are given. They hold no screen state.

**Stores** (`ConversationStore`, `ProjectStore`, `MemoryStore`, `TaskStore`, `ProfileStore`, `ModelStore`, `SettingsStore`, `SyncStore`, `CloudUsageStore`) hold what more than one screen
needs, as `StateFlow`s with methods to change them. They are changed from the main thread only, and never read or
write the disk or the keystore on it: their providers do that work on `Dispatchers.IO`, as `FileStoreService` does.

**Loading at launch.** Building `AppDependencies` reads nothing. `AppCoordinator.start()` launches the reading:
first `SettingsStore.load()`, `SyncStore.load()` (its settings, journal and whether a token is kept) and where the
chat list was left, after which the lock is set from the settings and `isReady` turns true; `MainActivity` draws
nothing, holding the launch screen, until then, and intents from shortcuts, widgets and notifications wait for it
too, so the first frame is never drawn from the defaults. Then `SavedDataLoader` reads the saved prompts, the
personas and the memories, which are one small file each, and then the chats, projects and scheduled tasks, each
store on its own so that one unreadable store leaves the others full. The chats are read and decoded a file at a
time (`FileStoreService.loadEach`), never all held as text. A list kept as one file takes no change until it has
been read (`SavedListStore`), so that a save made early cannot write over what was saved before. Sync is
started only if all four were read, so that it never weighs the hub against a list that only looks empty; then the
models are asked for. The background sync job keeps the same rule (below).

**Planners** (`GreetingPlanner`, `ReplyNotificationPlanner`, `TaskNotificationPlanner`, `SyncPlanner`) each make decisions
from plain values and touch nothing: which line an empty chat opens with, whether a finished reply or a task's answer
is announced and in what words, and which copy of a synced item wins.

**Data providers** are the seams. Each is a class of function-typed properties with a `live()` factory in its
companion:

```kotlin
class SpeechDataProvider(
    val synthesize: suspend (String, String, String) -> ByteArray,
    val fetchVoices: suspend (String) -> List<String>,
)
```

A test builds one from lambdas; nothing is mocked. Four providers, `AudioPlaybackProvider`,
`DictationProvider`, `NotificationProvider` and `CameraProvider`, are declared in `domain` but have their `live()` in
`app/integrations`, because playing sound, listening, notifying and the camera are the phone's business.

**Errors.** Services throw what the transport throws. The domain remaps those to `ChatError`, `SpeechError`,
`ImageError` or `ResearchError` where the meaning matters. A presenter catches at the action, logs the kind of failure (never its content),
and puts an `ErrorViewConfiguration` in its state for the screen to word.

**Retry repeats what failed.** The chat's banner offers Retry for a failure that trying again might not meet
(`canRetry`). `retryAction` asks for the models again when the failure on show is that of asking for them, even while an earlier
list is still held, and otherwise asks for the last reply again. A failure to read a reply aloud is shown
`withoutRetry`, since asking for the reply again is not what failed. "Try again" on a picture takes the old picture
away while the new one is made, and the attempt puts it back as it ends (`finishPicture`) if it fails or is stopped
and leaves nothing in its place.

**Reading a reply aloud as it is written.** `SpokenReplyFeed` hands the reply to `SentenceChunker` a piece at a
time, and the chunker remembers whether the text so far ends inside a fenced block of code: the block is left out
however many pieces it arrives in, and the sentence after it is spoken. In a voice conversation the first turn of a
new chat does not wait for the chat's name (`submit`): the turn is over when the reply is, so the last sentence is
said and listening begins again while the name is still being written.

## Searching for news

A search server's news engines are often out of order, and answer with stories years old. So for a question about the
news `SearchDataProvider.news` asks the news category and, at the same time, the general web for the last week.
`NewsSelector` keeps only dated stories of the last two weeks that share a word with the question, and takes one from
each list in turn. Either may fail; the web at any time is asked only when both found nothing.

## A release build

`release` blanks every server address and the default model, whatever `local.properties` holds. `checkReleaseConfig`
runs before `assembleRelease` and `bundleRelease`, and fails if a private value is in the generated `BuildConfig`, or
if there is no address for reports (`ReplyReport.kt`, which opens the user's own e-mail app) or no privacy policy.

## Cloud providers

Beside the user's own server, a model can be reached at a cloud provider with the user's own key: OpenAI, Google
Gemini, OpenRouter, Anthropic, or any service that speaks the OpenAI chat format at an address the user gives
(`CloudProviderKind`). A chat with such a model goes from the phone straight to that provider. The pages are in
Settings, under Servers & sync: Cloud providers (`CloudProvidersPage`), and one page for each (`CloudProviderPage`).

- **One seam.** The interactors ask `ChatDataProvider` for a turn and do not know who answers. `ChatRouter` picks a
  `ChatTransport` (a class of closures) by the model: `ChatDataProvider.ollama` for the server's models,
  `OpenAiTransport` for OpenAI, Gemini, OpenRouter and the custom provider, `AnthropicTransport` for the Messages
  API. Each has its service and DTOs in `data` (`OpenAiChatService`, `AnthropicService`). `ChatDataProvider` takes
  the chat server's address as `String?`: a server's model with none is `ChatError.ServerNotConfigured`, and a
  provider's model needs none (`ServerSettings.chatUrl`).
- **The model's identifier says where it is found.** `ModelAddress` is the one place that builds and reads it: a
  provider's model is `provider::name` (`openai::gpt-x`), a server's model is its name as before, and a lowercase
  prefix this version does not know is a provider it cannot route to. It is saved and synced as the same `modelId`
  string.
- **A chat is never moved to a provider by itself.** `ModelFallbackRule` settles the model when none is chosen or
  the one chosen is not listed (`ChatPresenter.selectAvailableModel`, opening a chat, a new chat, Tidy memories).
  The model wanted is chosen wherever it is listed; when it is not, only a model on the user's own server may stand
  in, and with none no model is chosen and sending says "no model".
- **Nothing leaves before the user agrees.** `CloudConsent` keeps, on the phone only, which recipients
  (`CloudRecipientKind`: each provider, and the service behind the server's own cloud models) chats may be sent to.
  `ChatRouter.route` is the one way to any model, and throws `ChatError.ConsentNeeded` for a recipient not agreed to,
  whoever asks: a chat, voice, or a request made beside a chat. The chat asks first (`canReach`), before anything is
  cleared, in `ConsentDialog`, and goes on with what was asked once the user allows it. It is asked once for each
  recipient, and again after a key is removed, the custom provider moves, or everything is erased.
- **The keys** are sealed by the phone's keystore, one to a provider (`CloudProviderKeyVault` over `SealedVault`),
  in preferences that are kept out of every backup and device transfer (`CloudKeyStorageTests` reads the manifest
  and the rules). The `domain` sees them only through `CloudKeyVault`, and holds each as an `ApiKey` (`data`), which
  shows nothing of itself in `toString`. A key is sent in the provider's own header and nowhere else, by a client
  that follows no redirect and keeps no cache or cookies (`CloudHttp.client`); what a provider says back is scrubbed
  of the key before it is kept. A key is printable ASCII with no spaces, and its last four characters are shown
  only of a key of twenty characters or more. The key being typed lives in `CloudProviderForm` while its page is
  open: it is never in saved state, and it is emptied as the page opens and as it is left. Erasing everything
  forgets every key and the custom provider (`CloudProviderStore.reset`). Android empties the keystore and the
  preferences when the app is removed, so there is no mark of a first launch as on iOS.
- **Plain HTTP** (`CloudAddressPolicy`) is allowed only to an address that is loopback, private, link-local or
  carrier-grade (the tailnet's range), a name of one word, or a name ending `.local` or `.ts.net`; everything else
  is HTTPS or refused, and nothing is sent to an address that is refused. A host the platform would read as a
  number (hex, octal, one to four parts) is judged as the address it stands for, and the request is made to that
  address written out, so that what was judged is what is reached. An IPv4 address carried in IPv6 is judged as
  IPv4, and a URL with a user name or password is refused. The user's own servers are held to the same rule: the
  one web client (`HearthHttp.client`) checks every request before it connects, and every hop of a redirect.
  `network_security_config.xml` cannot name a range of addresses, so it permits plain HTTP to any host; the rule
  itself is what keeps a key, a hub's token or a message off a plain connection on the internet.
- **The custom provider** keeps its name and address in `cloud-provider.json` in the app's files, and its key in
  the keystore. All three are checked together and saved together (`CloudProviderStore.saveCustom`). A key found
  where there was no custom provider is forgotten, as is the key when the scheme, host or port changes.
- **A key that cannot be read is not "no key".** The store marks the provider `CloudFailureKind.KEY_UNREADABLE`,
  the settings say so, `CloudProviderDataProvider.endpoint` throws it, and nothing is sent. The keys are read again
  each time the app comes to the front (`ChatPresenter.rereadCloudKeysAction`, from `foregroundChanged`).
- **`CloudProviderStore`** holds how each provider stands. Its methods suspend, since the keystore is read off the
  main thread, and it knows of no key until `load()`, which the coordinator calls with the settings.
  `ModelStore.models` is the server's models followed by the providers'. The lists are asked for when the Cloud
  providers page opens and by Test; the chat asks only providers that have not answered yet.
- **Tools** (`CloudTools.kt`). A provider's model known to call tools (`ChatModel.canUseTools`) is offered the same
  ones as a server's: it searches by itself and keeps memories, under the same rules. Known are OpenAI's, Gemini's
  and Anthropic's own, and those OpenRouter lists so. The custom provider's are not, and keep the search toggle.
  OpenAI is asked through its Responses API (`OpenAiResponsesTransport`), since its newest models call no tools
  through chat completions. A result goes back in plain words as the user's message, saying that the user did not
  write it, and not as each provider's own signed form of call and result.
- **Effort.** OpenRouter's and Anthropic's lists say which models think. OpenAI's and Gemini's do not, so
  `CloudEffort` knows them by name, and which levels each family takes: one it lacks is refused. Off is sent as
  `none` where a model can stop, and as the least level it has where it cannot.
- **What a cloud model is not given.** Scheduled tasks are offered the server's models only (`TaskModels`).
- **Side requests** (a title, follow-up questions, a summary, Learn from this chat, Tidy memories) follow
  `SideRequestRule` (`ChatPresenter.sideRequestModel`, `MemoryTidier`): to a model on the user's server when one is
  set, one the server runs itself before one it passes on (`:cloud`), and to the cloud model only when no chat
  server is set. When a chat is summarised is judged by its own model; the summary is written by the side-request
  model, and one request carries no more than half of what the smaller of the two takes (`ChatCompactor.plan`).
- **The stream** of a reply (`cloudEvents`) is split at the line feed alone, a carriage return before it dropped. A
  line past a megabyte is refused, `[DONE]` ends it, and an answer of success with no line of `data:` at all is
  `HttpError.InvalidResponse`, shown as the provider not being reached.
- **What a model can do** is said only where its list says it: a model listed by name alone is
  `ChatModel.undescribed`, may be sent pictures, and is not said to see them (`isKnownToSee`); one with `embed` in
  its name is left out. An OpenRouter model whose entry has `reasoning.mandatory` is sent no `reasoning` when
  thinking is Off.
- **Names and groups** where a model is chosen come from `ModelGrouper` and `ModelNamer` (`shared/ModelLabels.kt`):
  on your server, cloud, then a group for each provider, and `name · Source` for models that share a short name.

## Projects

A project gathers chats round a subject. It has a name, instructions and reference files, and every chat in it
is given the instructions and can draw on the files.

**Where it is kept.** A `Project` is one JSON file in `Projects/`, as a `Conversation` is one in `Conversations/`.
It lists what it keeps of each reference file (`ProjectDocument`: name, characters, words, pages, a fingerprint of
the text); the texts are kept apart, one UTF-8 file each ([Reference files, passages and citations](#reference-files-passages-and-citations)).
A conversation carries the `projectId` of its project, or none. Both are read with defaults for anything absent,
so what was saved before projects existed still loads, in no project.

**Who decides where a chat belongs.** `ConversationStore` does, the way it decides whether a chat is pinned: once
a chat has been saved, saving a copy of it cannot move it, and only `setProject` can. A chat that has not been
saved yet carries its project in the copy the chat screen holds, and keeps it at its first save. Deleting a
project goes through `ProjectInteractor`, which first takes the project off every chat and then deletes it, so
the chats are kept and none is left pointing at a project that is gone.

**What the model is told.** `ChatInteractor.Turn` carries the project, and `PromptBuilder` puts it in the system
message after the user's own instructions (`PromptBuilderProject.kt`). Reference files are quoted between a
marker made up afresh for every turn and described as material, never instructions. They share one allowance of
60,000 characters. Files that fit it are given whole. Longer ones are given as the passages nearest in meaning to
the question where searching by meaning can tell them
([Reference files, passages and citations](#reference-files-passages-and-citations)), and are otherwise searched
by their words: `PassageFinder` cuts them into
passages, scores each by the words it shares with the user's last two messages (BM25, so it matches words, not
meanings, and needs no model or server), and the best that fit are quoted in the order they stand, with `[…]`
where text was left out. When nothing in the question matches, the files are taken in order instead and the
model is told which was cut short and which left out. A long file attached to a message is searched the same
way, by what was typed with it. `Spec/vectors/passages.json` holds both apps to the same choice. A project that has
reference files closes the memory tools for its chats, exactly as an attached file does: what is in a file must
not be able to plant a memory. A project with instructions alone leaves memory open, since the user typed those.

**The screens.** The drawer lists the projects above the chats: Pinned, then Scheduled tasks (the chats a task
filed, newest first, with **Manage** leading to the tasks page), then the dated groups. Projects, Pinned and
Scheduled tasks fold away under their headings (`DrawerFolds`, `DrawerFoldingHeading`); which are folded is the
presenter's state, kept between launches by `DrawerFoldPreference` and forgotten by an erase. Search is a round
button beside the brand that opens the field; what it finds takes the groups' place ([Searching the chats](#searching-the-chats)). Each chat is under one
heading only, so a task's chat is not listed again under its day, and a pinned one stays under Pinned. Choosing a
project narrows the list to its chats, and `DrawerSections` does the narrowing and the grouping. Two sheets belong to projects, each a feature
of its own: `project` makes and edits one (a full-screen dialog on a phone, a dialog in the middle of a wider window),
`projectpicker` files a chat (a bottom sheet). The coordinator holds one value,
`projectSheet`, for both, so that the picker can give way to the editor when a new project is wanted for a chat;
`RootView` draws whichever it names over everything else.

## Searching the chats

The chat list's search field ranks the chats by the words typed and shows, beneath each chat found in a message, a
line of that message. Choosing one opens the chat at the message. It is the iPhone app's search, rule for rule.

- **Off the main thread.** `DrawerPresenterSearch.kt` waits for the typing to pause (`DrawerSearch.DEBOUNCE_MILLIS`,
  200 ms; a change of the chats is waited on as a change of the words is, so a reply being written, which saves its
  chat many times a second, has the chats read once when it rests), cancels the search before, and asks
  `ChatSearchInteractor` through `DrawerSearch`, a provider of two functions that a test replaces. The interactor
  reads the chats into a `ChatSearchIndex` once for each state of the store (every chat's id and `modifiedAt`), in a
  task of its own that a keystroke does not cancel and that overlapping searches share, keeps it in memory while no
  chat's stamp changes and gives it up when the field is cleared. A reading is stopped, between chats, when the chats
  are asked for in another state, so one is under way at most; one that fails is not kept, and the next search reads
  again. A search that fails is logged by its kind alone and lists nothing. Nothing is written to disk. The list runs the search again whenever
  `DrawerPresenter.searchKey()` changes; while the list is out of sight (the drawer closed: `isOnScreen`, which the
  coordinator answers) nothing is searched, though words typed always are. What a search found is shown only if its
  words and project are still the ones looked at when it arrives; if they are not, the search is made again. Until
  the first search answers, the list and its folded sections stay as they were.
- **What is read.** Each title and each message of the thread on screen is one text; versions set aside, other
  attempts at a reply, reasoning, pictures and files are not read, so a message found is one the chat shows. At most
  20,000 characters of a message and 16 MB of message text in all are read, the most lately active chats first;
  chats beyond that are found by title. Private, imported and task chats are searched as any other, a chat whose
  deletion can still be undone is not, and while a project's chats are being looked at only they are found.
- **The words** (`ChatSearchWords`) are runs of letters and digits, compared without case, accents or width
  (`TextFolding`); each Chinese character or kana is a word of its own. A word typed matches any word that begins
  with it (a single character only itself). A single plain letter or digit is left out when anything else was typed,
  and of the rest the commonest words (`PassageFinder.commonWords`) are left out unless they are all there is. At
  most eight are used.
- **The order.** Every text is scored with `WordRanking`, the same BM25 sum `PassageFinder` uses. Chats are listed
  by how many of the words they hold anywhere, then by three times the title's score plus the best message's, then
  by `updatedAt`, newest first, then by identifier. A run of two or more Chinese or Japanese characters typed
  together must be in the chat's title or in one of its messages as that run. At most 100 are listed.
- **As typed.** When that finds no chat, the chats whose title or thread on screen holds what was typed as it stands
  (folded the same way) are listed, newest first, each with the first message that holds it: this finds part of a
  word, symbols, emoji, and writing with no spaces between words. White space is compared as the line shows it: every
  run of spaces and line breaks, typed or in the chat, is one space (`collapsingWhitespace`), so words typed a space
  apart are found a line apart. Of a message the same first 20,000 characters are looked at. It reads every message
  again for each search, which is the slowest thing a search does; it stops between chats when it is overtaken.
- **The line** (`ChatSearchSnippet`) is the message without Markdown's marks (`MarkdownPlainText`, which the list of
  bookmarks uses too, for the first 2,000 characters of a message; it reads at most 20,000 characters of whatever it
  is given, and none of its patterns goes back over what it has passed, so no text is slow) on one line, from the first word that begins within 12 characters before the first match, for
  at most 120 characters, ended between words, with `…` where something was left out, and the places of the matches
  for showing them stronger (`DrawerSearchResults.kt`).
- **Going to the message** is the one request a bookmark makes too (`ChatPresenterJump.kt`): `openAction` opens the
  chat and `jumpAction` sets `ChatViewModel.scrollRequestId`, which `messageJump` takes once, stops the list following
  its end, scrolls to the message and marks it for a moment. A message no longer in the thread on screen is not asked for.

## Tags

A chat can carry tags: short labels the user makes up. They are `Conversation.tags`, in the order they were added.
There is no list of tags anywhere else: a tag exists for as long as some chat carries it, and
`ConversationStore.tags` counts the tags in use off the chats, once for each state of the list.

- **The rule** is `TagRule`, pure and held to `Spec/vectors/tag_rule.json` with the iPhone app. Every step is said in
  Unicode code points, never UTF-16 units or a language's own order, so `lowercase()`, `compareTo` and `Collator` are
  not used for tags. Where a whole character ends is `TagCharacters`' to say. A tag holds at most 24 code points and a
  chat at most eight tags, none twice; case does not tell two tags apart and accents do. Android 9 does not know the few capitals Unicode gained after version 10
  (Georgian ones), so there the two cases of such a word are two tags.
- **Saved and synced** as an optional `tags` array, left out when empty. Whatever is read is put through
  `TagRule.cleaned`. Adding or removing one stamps the chat as a rename does and leaves its place by date alone, and
  `save` keeps the store's tags, as it keeps the pin. A private chat has none. Tags kept beside a chat by a version
  that did not know them are read into it at the first sync (`adoptNewlyKnownFields`), after any it has of its own.
- **Writes of one chat keep their order** through `FileStoreService`, whose queue a write joins as it is asked for.
  The list is always changed before the file is written (`ConversationStore.write`), for a copy from another device
  too, so a change made meanwhile builds on it; a write that fails puts the old copy back only if the chat has not been
  changed since.
- **The sheet** (`tags/`, shown as `ProjectSheetKind.TAGS`) is opened by "Tags…" in a chat's menu in the list and in
  the open chat's own. A comma or the keyboard's Done ends a tag. The field is cut in the same step as the change to
  it and only the saving waits. Its rows are settled as it opens, so none moves from under a finger. Done, back and a
  swipe down first add a tag typed and not entered; Done waits for every change still being saved, and if
  one cannot be the sheet comes up again with what was typed.
- **In the chat list** (`DrawerPresenterTags`, `DrawerTagRows`) the tags stand under a heading that folds. A tap lists
  one tag's chats, until it is tapped again, cleared, a project is chosen or no chat carries it any longer.
- **Searching.** A chat's tags are one more text in `ChatSearchIndex`, weighted 2 (title 3, message 1). A row shows
  the message found, which a tap jumps to, and the tag only where no message was. Search by meaning does not read tags.

## Reference files, passages and citations

A project may hold a library: whole books, as PDFs or text. It is the iPhone app's "document passages and
citations", rule for rule; what is synced did not change.

- **Picking.** The picker offers every kind of file (`*/*`): phones give most source code no kind of its own or a
  wrong one (`.kt`, `.swift`, `.go`, `.rs` and `.toml` are "any bytes", `.ts` a video), so a list of kinds greys out
  plain text. What is picked is told apart by what is in it. The picker hands the addresses to
  `ProjectPresenter.pickedFilesAction`, which reads them in the presenter's own scope, so that the reading goes on
  while the sheet is drawn again, as when the phone is turned. Until it ends `isAddingFiles` is set: Save is off, so
  that a project is never saved without files still being read, and the plus of "Add files" is a spinner described
  as "Reading files". Closing the sheet stops the reading. What a project keeps of each file (`ProjectDocument`, with
  its word count and fingerprint) is made by the loader, off the main thread. The chat's attachment picker is as it
  was (`AttachmentLoader.DOCUMENT_TYPES`).
- **Reading a picked file** (`ProjectFileLoader`, over the pure `FileTextReader`, `FileTextDecoder` and `FileBytes`).
  A PDF said to be over 100 MiB is refused as too long before it is opened. Otherwise it is copied into the app's
  cache, no further than 100 MiB, and PDFBox reads it from there with its own scratch space on disk too
  (`MemoryUsageSetting.setupTempFileOnly`), never whole in memory; the copy is removed whatever happens. It is read
  a page at a time: each page trimmed, any form feed of its own taken out, followed by a form feed (U+000C), the
  pages joined by line breaks (`DocumentPages`), so the pages travel in the text itself and a text without a form
  feed has none. The reading stops once there are more than 5,000,000 characters, and between pages once it is no
  longer wanted. No text on any page is a scanned PDF; one that is locked or does not open could not be read.
  Anything else is read as text: over 32 MiB it is not opened, and its bytes are read straight into room of the size
  it was said to have; a byte-order mark decides the encoding; without one, an even number of bytes with NULs in at
  least four pairs in ten and all in one place is UTF-16; otherwise a NUL, or more than a tenth control bytes, is
  not a text file; then UTF-8, strictly, or with U+FFFD for each stray byte where no more than one byte in a hundred
  is stray among real multi-byte characters, or as Windows-1252 where there is nothing of UTF-8 about it.
  Windows-1252 is read from a table of the app's own, not the device's decoder, because decoders differ over the
  five bytes it gives no character (0x81, 0x8D, 0x8F, 0x90, 0x9D): here each is the control character of its own
  number, as Windows and the web read them, on every device; every byte so has a character, and Latin-1 is never
  fallen back to. A known limit, the same on the iPhone: an older file with many accented letters in which one pair
  of bytes happens to be UTF-8 (É before a no-break space, `C9 A0`) is taken for damaged UTF-8 and refused as not
  text. `\r\n` and `\r` become `\n`, and the blank space round the text is trimmed as Foundation's
  `whitespacesAndNewlines` trims it (tab, U+000A to U+000D, U+0085, every space and line separator;
  `FileTextReader.isTrimmed`), before anything is counted or fingerprinted; the text of a PDF is not trimmed, so
  that its last page keeps its form feed. No more text is kept while decoding than a file may hold: past
  5,000,000 characters the rest is only gone through, so that the refusal is what it would have been. A web page
  (`.html`, `.htm`, `.xhtml`) goes through `HtmlTextTransformer`, never a web view. Blank text is empty, more than
  5,000,000 characters (code points) too long. Android has no reader of its own for rich text, so RTF picked under
  any kind is refused. The sheet says which files were not added and why (`FileRefusalDialog`). A file attached to a
  message still goes through `AttachmentLoader`, cut at 2 MB; a project's files never do.
- **Where the texts are kept** (`ProjectDocumentProvider`): `files/ProjectDocuments/<project-id>/<document-id>.txt`,
  both names lowercase UUIDs and nothing else, so no identifier leads out of the folder. `ProjectStore.save(project,
  added)` writes new texts before the project's JSON and removes texts no longer listed after it; a listed file
  that is neither newly added nor has a text kept is dropped from what is saved. Each text is flushed to the disk
  (`fd.sync`) before it takes its name (`FileStoreService.save(isDurable = true)`), since the JSON that lists it, or
  that drops it from inside itself, is written only after; chats and everything else saved often go without the
  flush. `save`, `applyRemote` and every removal hold one `Mutex` (`ProjectStore.changes`) across their file writes,
  so a copy from another device still being written when the user taps Save is finished first and the edit is made
  to it; sync and the passage reader are told once the lock is let go. Deleting a project removes its folder after
  `ProjectInteractor` has released its chats; erasing everything empties `Projects` and `ProjectDocuments`
  themselves, so a project that is on disk and not in the list goes too. `ProjectStoreFiles.kt` reads them:
  `files(project)` is every text or `null` if one is unreadable (what sync sends), `readableFiles` leaves the
  unreadable out (what a chat is given). A text whose length is not the record's `characterCount`, an empty or
  cut-short file say, counts as unreadable, and is never sent as the file's text.
- **Projects saved before this** held the texts in their JSON. `ProjectDocumentMigration`, run as each project is
  read, writes each text to its file and only then saves the project again with light records, under the stamp it
  had, flushed to the disk like the texts. Stopped part-way it does the same again at the next launch. If a text
  cannot be written the JSON is left untouched and the project is not shown for that launch; the projects are then
  reported as not all read (`ProjectsNotAllReadException`, carrying those that were), exactly as chats that fail to
  load are, so `SavedDataLoader.load` is `false` and sync does not run that launch: the hub's copy of a hidden
  project is never weighed against a list it is missing from. Each project's JSON is read and moved before the next
  is read (`FileStoreService.loadEach`).
- **Passages.** `PassageFinder` cuts the whole text, form feeds and all, into passages of up to 1,200 characters; it
  goes through the text by position, so one line of a million characters is cut as fast as many. A passage's
  ordinal counts from one; its page is the form feeds in the passages before it, plus those in its own leading
  white space, plus one, and never past the last page (`DocumentPages.pages`). A known limit: the cutter counts
  UTF-16 units and the iPhone's counts Characters, so for a text with emoji, combining marks or other characters
  the two count differently, the same ordinal can be a different passage on each. Its output is pinned by the shared
  Spec vectors and is not to be changed for this. It matters only to a cited passage opened on the other kind of
  device, which falls back safely (see Citations).
- **The passage index** (`PassageIndex`, `PassageIndexFile.kt`) is `MeaningIndex/passages.bin`, beside the chats'
  index and left out of backups with it; never synced. Layout `HPI2`, little-endian: vector length, model name,
  the chat server's fingerprint (the value `HMI3` keeps), then for each file its UUID, the fingerprint of its text,
  how many passages it has, how many are read, and that many vectors of signed bytes (zeros for one the server
  made nothing of). The reader works every product of counts in 64 bits and weighs it against the bytes left
  before setting anything aside, for both files (`MeaningFileReader.bytes(count, size)`).
- **Reading the files** (`MeaningSearchInteractorDocuments.kt`, `MeaningSearchStoreDocuments.kt`) follows the
  chats in the same background reading, and only for projects whose files come to more than 60,000 characters.
  Sixteen passages to a request, each on one line after the model's document prefix (`-` for a blank one), resumed
  from the read count where the fingerprint and the passage count are what they were. It waits, stops and skips as
  the chats do. Nothing is read or let go of until the saved projects have been read (`projectsLoaded`). After each
  answer the file is asked about again: of one removed meanwhile nothing is kept. The file is written under the
  chats' rule (5,000 passages, or a minute, asked after each request), at the end, and by `saveNow`. It is cleared
  with the chats' index; removing a file or a project lets go of just its entries
  (`ProjectStore.onDocumentsChange`).
- **Each turn** (`ChatInteractorProjectFiles.kt`), before the prompt is built: up to 60,000 characters the files
  are given whole. None of it is done on the thread the reply is collected on: the texts are read on the IO
  dispatcher, the search by meaning has its own thread, and the prompt itself, in which long files are cut and
  matched by their words, is built on `ChatInteractor.background`, as the citations are read at the end. Beyond that, if searching by meaning is on with an allowed model, the address is settled and
  every file with anything in it is wholly read as it stands, the question (the last two user messages, on one
  line, 2,000 characters, with the model's query prefix) is made a vector within eight seconds, every passage is
  scored, those over 0.15 are sorted (score, then the file's lowercase UUID, then ordinal), the best 200 are
  fitted into 60,000 characters best first, passing over any too long for the room left; with more than one file
  none takes over 30,000 until the others have had their turn (`PassageIndex.fit`). Nothing found, or any failure,
  gives the search by words exactly as before. A private chat in a project uses its files too; the question is
  sent to the user's own chat server and kept nowhere. Research and scheduled tasks do not use them.
- **Numbers.** Web results found before the reply are 1 to k, the passages k+1 to k+m, and results of a search the
  model asks for go on from k+m+1. The passages' paragraph, its wording the iPhone app's, asks the model to mark
  what it takes as `[n]`; a spoken turn is not asked.
- **Citations.** When a chat reply is finished, `DocumentCitations` reads the numbers it cites outside code
  (`ResearchCitationTransformer.citedNumbers`) and keeps, for each that is a passage's, a `DocumentSource` on the
  message (`documentSources`: number, file, name, page, ordinal, the first 200 characters). None for a spoken or a
  stopped reply. They are apart from `sources`, left out when empty, carried by each attempt in `otherVersions`,
  and on the wire an entry without a number, an ordinal or a UUID is dropped as it is read. Under the reply
  `ReplyFilesSection` lists them; a tap cuts the passage again from the stored file (`ProjectStore.citedPassage`).
  Where the passage at that ordinal does not begin with the stored excerpt, because the file changed or the reply
  was written on a device that cuts the text elsewhere, the stored beginning is shown with a note that the passage
  was not found in the file as it is now; only where no project lists the file, or its text cannot be read, does
  the note say the file is no longer in the project. Both exports list them, and then list the web sources without
  numbers.
- **Sync.** The project's body is rebuilt from the stored texts (`SyncInteractorProjects.kt`) and is what it
  always was, `documents[{id,name,text}]`. A project with a text that cannot be read is not sent. One the hub
  refuses as too large, or whose files plainly come to more than 20 MiB of characters, is passed over before its
  texts are read and noted in the journal (`keptHere`): from then no copy and no deletion from another device
  replaces it, only the stamp is noted, until the hub accepts a later version or it is deleted here. The version the
  hub refused is kept in the journal beside it (`refused`), so that after a restart an unchanged project is still
  passed over before its texts are read; it goes when `keptHere` does, and also when the hub changes, since another
  hub is asked afresh. A received
  project writes only the texts whose record changed, and a file counts as unchanged only if its text is in fact
  kept.

## Searching by meaning

Beneath the chats the words found, the chat list shows, under **Related**, chats about what was typed that share no
word with it. It is the iPhone app's search by meaning, rule for rule, and it is off until switched on in
Settings › Chats › Search by meaning (`MeaningSearchPage.kt`, `SettingsPresenterMeaningSearch.kt`).

- **Only the user's chat server.** A vector is made by `POST {server}/api/embed` (`OllamaService.embed`) on the chat
  server and nowhere else. `EmbeddingModelRule` says which models are offered (those the server says can embed, or
  whose name holds `embed`, that it runs itself) and which may be sent to: never one whose name ends `:cloud` or
  `-cloud`, never a cloud provider's (`provider::name`). The rule is asked again before every reading and every
  search. It also holds the few words some models want before a text (`search_query: `, `search_document: `).
- **What is read.** One vector for each message of the thread on screen of each chat that is not private: the words
  as the search's line shows them (`MarkdownPlainText`, one line), the first 2,000 characters, and nothing of a
  message shorter than 10. Titles are not read. A private chat is never sent, and one made private while the chats
  are read is not sent and is let go of: `MeaningSearchStore` answers for each chat, from the store as it then
  stands, before the chat, before each request after its first, and once more after the last answer, before the
  vectors are kept: a chat that went or became private while its only request was with the server is not kept.
- **The index** (`MeaningIndex`) holds the model it was made with, what the chat server's address comes to (FNV-1a
  over the UTF-8 of `ServerSettings.ollamaUrl`; never the address), and, for each chat, its `modifiedAt` when it
  was read and, for each message, its
  identifier, a fingerprint of its words (FNV-1a over their UTF-8, without the model's prefix) and its vector as
  signed bytes (normalised, times 127, rounded). A chat is read again only when its stamp differs, and then only the
  messages whose words have no vector yet. It is kept in `MeaningIndex/index.bin` in the app's files
  (`MeaningIndexFile.kt`, the iPhone app's layout, version `HMI3`, written beside the file and moved into place),
  which the manifest keeps out of every backup and transfer; it is never synced or exported. A file that cannot be
  read (which is logged by the kind of failure, and not tried again until the app is next started), is of another
  version (`HMI1`, `HMI2`) or another vector length is no index, and the chats are read again. Chats and
  messages are keyed by their identifiers as UUIDs, so one the iPhone app wrote in capitals is the same chat; a chat
  whose identifier is not a UUID is not indexed.
- **The reading** (`MeaningSearchInteractorReading.kt`) is one at a time, on one thread of its own at background
  priority (`AppCoordinatorMeaningSearch.kt`), sixteen messages to a request, the most lately active chats first,
  saved every 5,000 messages, whenever a minute has gone by since the last saving (or the reading's beginning) with
  something read, at the end, and, if anything was read since, when the app goes out of sight
  (`MeaningSearchStore.saveNow`). `MeaningSearchStore.refresh()` asks for a reading: when the saved chats have
  been read, when the app comes forward, after each search by meaning, when a turn ends and its reply or picture is
  saved (`ChatPresenter.onTurnEnded`), when a ChatGPT export has been brought in, when sync has taken in chats from
  another device, when the setting or the model changes and after Clear. Asked for while one runs, it
  is followed by exactly one more. Nothing is read while searching by meaning is off, there is no address or allowed
  model, Battery Saver is on (`PowerManager.isPowerSaveMode`), or everything has been erased. Two more things must
  hold. The saved chats must have been read (`chatsLoaded`, told by `AppCoordinator.load` only when every store was
  read): a reading lets go of every chat it is not shown, and before then, or after a failed load, there look to be
  none. And the chat server's address must be the one last acted on (`settingsLoaded`, `settingsChanged`, `clear`):
  the servers page keeps the address at every key, and one half typed is sent neither a chat nor what was searched
  for; it is acted on when the page is left or the app goes out of sight. A reading that fails in any other way is
  logged by its kind and ends there; the next asked for goes on. While a reply is being
  written the reading stops, keeping what it made of the chat it was in under a stamp no chat has, and is taken up
  five seconds later; for Battery Saver it does not wait. A server that cannot be reached (an `IOException` that is
  not an `HttpError`) ends the reading without a word; any other failure passes over that one chat, which is not
  tried again until it changes or the app is next started, and three in a row end the reading. Another model,
  another chat server (by the address's fingerprint, so also one changed while the app was ended), or
  vectors of another length, throw the index away; a counter of the index's generations keeps what a reading
  brings back for an index that has since gone from being stored or written.
- **A search** follows the search by words in the same cancellable task (`DrawerPresenterSearch.kt`, through
  `DrawerSearch.related`), so the chats the words found never wait for it. The chats those found are left out, and
  so are private chats and, while a project is looked at, every chat outside it. What was typed, on one line and cut
  to 2,000 characters, is made a vector in one request that is given eight seconds; a failure finds nothing and says
  nothing. Every message in the index is scored (the dot product over 127), and a chat is shown by its best
  message when that betters the cut: with twenty messages or more, the mean of all the scores plus 0.12 and at
  least 0.3; with fewer, 0.5 (`MeaningIndex.cut`; the numbers were found by trial against a real server). At most
  twenty, closest first. Battery Saver does not stop a search.
- **In the list** (`DrawerSearchResults.kt`) a related chat has the line of its message, with nothing marked, and
  opens at that message. The heading shows only while there are some. "No chats found" is said only when neither
  search found a chat and the related ones are not still awaited (`DrawerSearchListing.isEmpty`).
- **Deleting it.** Switching it off deletes the index; Clear deletes it and, while it is on, has it made again; so
  does leaving the servers page, or the app going out of sight with it open, with another address for the chat
  server. Erasing everything (`EraseInteractor`) stops the reading, drops one that was owed and deletes the index,
  once before the chats go and once after the settings have, and nothing is read until the settings next change.
- Nothing of a chat or of what was typed is logged: a failure is named by its kind alone.

## Deep research

Research answers one question with a report written from pages the app searched for and read. It is a turn like
any other: it runs with the chat's selected model, streams into a reply, and is saved in the conversation. It
mirrors the iPhone app step for step, with the same bounds, prompts and wording.

- **Switched on, or chosen as the effort.** Research is a switch in the + menu, under More, and
  again the last entry of the model sheet's Effort menu: "Deep research", with a line on what it does, under the
  thinking levels. Both are shown only where there is a search address, and both are the one flag
  (`isResearchMode`), so a change made in either place shows in the other. `EffortChoiceKind` is what the next
  message is given: `Thinking(ThinkingLevel)` or `Research`. The Effort menu is one choice at a time, a radio
  button each: choosing research leaves no level marked, and choosing a level switches research off
  (`selectEffortAction`). Research is never a thinking level and is never sent to the model as one; while it is on
  the model thinks at the level last chosen. A thinking level is saved for every chat
  (`ServerSettings.thinkingLevel`); research is only `ChatViewModel.isResearchMode`, which belongs to the open
  chat, is not saved, and is cleared by a new chat, by opening another chat and by picture mode, as switching
  research on turns picture mode off. Whether it is in force is `isResearchChosen(settings)`, which also wants a
  search address, so taking the address away takes research with it. The field is shown where the model thinks or
  research can be had; for a model that cannot think it lists the one ordinary choice, "Standard", and deep
  research. It shows the chosen entry's name, in `pine` while that is research. The sheet has no Effort field
  while it lists picture models.
- **Picture mode is a row, not a switch.** "Make a picture" is the first row of the + menu's second group, above
  "Schedule a task" and "New project", shown where there is a picture server. Like the other rows it closes the
  menu and then acts (`togglePictureModeAction`); while picture mode is on the row has a tick at its end and is
  heard as selected, and choosing it again turns picture mode off. In the composer the picture chip is followed
  by a button that adds a photo to change (`PicturePhotoButton`); it and the menu's Photo library row open the
  system's photo picker through the one `rememberPhotoLibrary`.
- **The run** is `ResearchInteractor.run`, a `Flow` of events, built on the same `ChatDataProvider` and
  `SearchDataProvider` as a reply, so requests go to the same model through the same service and pages are read
  through `PageService` and its `PageAddressPolicy`. In order: plan (one request), search each query, choose the
  pages, read them a few at a time, take notes on each (one request a page), ask once whether anything important is
  missing (one request) and, if so, search, read and note once more, then write (one streamed request).
- **What is pure** sits in transformers: `ResearchQueryParser` reads queries out of JSON, fenced JSON, objects or
  plain lines, and falls back to the question; `ResearchSourceSelector` drops repeats by normalised address, lets
  the searches take turns and caps the pages from one site; `ResearchPromptBuilder` words each request and fences
  page text and notes between markers made up for the run; `ResearchCitationTransformer` turns every citation into
  a plain `[n]`, removes any number with no source behind it, and cuts the sources to those cited, renumbered in
  order. Citations inside code and the text of links are left alone.
- **Bounds** are the constants of `ResearchLimits`: queries, sources, sources from one site, pages fetched at once,
  note requests at once, the wait for a page, characters read from a page, characters of one page's notes, and
  characters of notes handed to the writer.
- **What stops it.** A search or a page that fails is passed over. With nothing to write from it throws a
  `ResearchError` that says which step came to nothing (`SearchFailed`, `NothingFound`, `NothingReadable`,
  `NothingRelevant`) and no report is written. The model failing on one page loses that page; failing on all of
  them is the chat server's error. Stopping cancels the coroutine that collects the flow, and with it every fetch
  and request under way: the pages and the notes are children of that coroutine, and the services close their
  connections when their caller is cancelled (`Call.await` in `HearthHttp.kt`), so nothing is left running.
- **Kept** as an ordinary reply whose `Message.isResearch` is set, with the report as its text and the cited pages
  as its `sources`, so "Try again" researches again whether or not research is still switched on, keeping the earlier report as
  a version. A chat saved before there was research reads as having none. A report stopped part of the way is kept
  as far as it got, tidied in the same way; one stopped before it had a word is dropped, and the earlier report is
  shown again if it was another attempt. The sources close memory for the rest of the conversation, as any web
  search does, and research itself reads no memories. It is announced like any reply when it finishes.
- **On screen**, `ChatPresenterResearch.kt` keeps the step in `ChatViewModel.researchStep`, which `MessageSection`
  words as a line in place of the report until its first words arrive, and `ResearchSourcesSection` lists the
  sources under a finished report by number, title and site. An ordinary reply that searched has a quiet line above
  it, "Searched the web" (`ReplySearchedLine`), lists its first few sources as links under it (`ReplySourcesSection`),
  and every reply with sources has a button beside its actions; the line and the button open them all in one sheet. Each source's mark is its site's icon, which `SiteIconProvider` fetches from the site once
  (`PageService.fetchIcon`, under the same public-address rules as a page) and keeps among the caches; it is asked
  for only while page reading is on, and until it comes the mark is the site's first letter. The composer's chip names the effort in the brand
  colour, where any other effort is in `mute`, and its field asks for a question to research. The logs hold counts only: never the question, a page's
  text or an address. Reducing a page to text is done off the main thread.

## The canvas

A reply may hold a piece of standalone work: a web page, a drawing, a document or a long block of code. The chat
shows a card in its place, and the card opens it in the canvas. Nothing about it is stored and nothing about it is
sent to the model; a piece is read out of the saved text of its reply each time it is wanted. It mirrors the iPhone
app rule for rule, with the same wording.

- **What a piece is** is decided by `CanvasExtractor`, a pure transformer over a reply's Markdown. It reads the
  text once, line by line, and cuts it into `CanvasSegment`s: stretches of ordinary Markdown and `CanvasPiece`s. A
  fenced block is a piece when it is HTML or SVG, by its language tag or by how it begins (`<!doctype html`,
  `<html`, `<svg`), or when it has at least `CanvasExtractor.MINIMUM_LINE_COUNT` lines, 15, as a `markdown`/`md`
  document or as code. Any other block stays in the Markdown around it, exactly as written, and is drawn by
  `MarkdownSection` as before. A fence still open when the text ends makes a piece that is not yet closed
  (`isClosed`), which is how a reply on its way is read. A block is closed by a bare fence at least as long as
  its own, and a Markdown document counts the fenced blocks inside it in and out.
- **Its kind** is a `CanvasKind`: `Html`, `Svg`, `Markdown` or `Code(language)`. **Its title** is the page's or the
  drawing's own `<title>`, a document's first heading, or else the nearest heading within twelve lines above it;
  with none, the screen names it for its kind ("Page", "Drawing", "Document", "Python code"; `shared/CanvasWording.kt`).
  **Its identity** is its place among the pieces of its reply, which cannot change while the reply streams, with
  the message's identifier: a `CanvasReference`.
- **Versions** are found by `CanvasVersionMatcher`, also pure: a piece anywhere in the chat is a version of the
  open one when it is the same kind (any two pieces of code are) and either has the same title or is the only
  piece in its reply. The canvas remembers the piece it was opened for and, at most, a version stepped back to;
  with none it shows the newest, so a version being written is followed as it arrives.
- **In the chat**, `ReplyBodySection` (`chat/CanvasCard.kt`) lays a reply out from its segments, with a card for
  each piece. A card whose piece is open in a reply still streaming shows that it is being written.
- **The screen** is `CanvasPresenter`, `CanvasViewModel` and `CanvasScreen`. The presenter is given two closures,
  the open chat's messages and the reply on its way, and builds a `CanvasViewConfiguration` from them whenever the
  coordinator tells it the chat has changed, so it holds no copy of anything beyond what is on screen. The view
  model holds what was opened, the version looked at, the choice of Preview or Code, and that configuration. A
  piece still being written is shown as code. Copy and Share are the screen's, as they are for a reply. The canvas
  does not know the chat: the root view hands it `MarkdownSection` to lay a document out with.
- **Opening and closing** go through the coordinator: the card calls `ChatPresenter.canvasAction`, the coordinator
  opens the presenter and sets `isCanvasOpen`. A wide window shows the canvas as a trailing column of `RootView`;
  `CanvasLayout` gives it half of the space beside the chat list and puts the chat list away while there is not
  room for all three (each of the chat and the canvas wants `canvasColumnMinWidth`), which needs no state of its
  own, so closing brings the list back, and the chat list's button closes the canvas while the list is crowded
  out. A narrow window shows a page that rises over the chat; the chat stays as it was beneath it, out of reach of
  touch and of a screen reader. Its web view is made only once the page has risen into place, and is clipped to it:
  one made during the slide could be drawn over the whole window. The canvas closes by its button, by the back button, by the lock, by the settings
  or a voice conversation taking the chat's place, and when its piece is no longer in the open chat, as when
  another chat or a new chat is opened.
- **A generated page is untrusted.** `CanvasWebPolicy` in the domain holds the decisions and `CanvasWebPreview`
  carries them out in an `android.webkit.WebView`, made only for a finished page or drawing and destroyed when the
  canvas goes:
  - the document is given with `loadDataWithBaseURL` at `about:blank`, so it has an opaque origin and no file or
    content address; file and content access are off; cookies, DOM storage, the database, form data and the cache
    are off or cleared;
  - scripts run, and nothing of the app is exposed to them (`addJavascriptInterface` is never called);
  - the network is refused three ways: `blockNetworkLoads` and `blockNetworkImage`; `shouldInterceptRequest`
    answers everything but `data:` and `about:` with an empty 403; and the policy puts a
    `Content-Security-Policy` first in the page's head (after its doctype, if it has one), which allows only what
    the page carries itself and no connection. The last matters: measured on the emulator, the first two alone
    let a WebSocket through, and the rules stop it;
  - `shouldOverrideUrlLoading` cancels every navigation but one to `about:`, the rules forbid sending a form, and
    `onCreateWindow` makes no window, so a link, `location.href`, a refresh and `window.open` all lead nowhere.
    The log notes that a navigation was cancelled and never its address;
  - permissions (camera, microphone), geolocation, file choosing and downloads are refused without asking;
  - a script put before the page's own (`CanvasWebPolicy.startScript`) takes peer connections out of the page's
    window and out of every frame the page makes, and has `sendBeacon` answer that nothing was sent. The engine
    does not know the `webrtc` rule, so this script is what stops WebRTC.
- **Peer connections in frames.** A frame starts with an empty document whose window has peer connections of its
  own, and a page can make one (an empty `<iframe>`, `srcdoc`, markup, `innerHTML`, a frame in a frame) and take
  `RTCPeerConnection` from it at once. `WebViewCompat.addDocumentStartJavaScript` (`androidx.webkit`), which the
  app now uses with every origin wherever the web view supports it, runs the script at the start of each
  document a frame loads, but measured on the emulator (WebView 113) it does not run in that first empty
  document, nor does a `frame-src 'none'` rule stop such a frame. So the script seals frames itself: every way a
  script makes a frame or reaches its window (inserting nodes or markup, `document.write` and `open`,
  `contentWindow` and `contentDocument`, shadow roots and the like) seals every frame in the page, walked by
  index, and installs the same script in each; a frame made by the parser is sealed by a `MutationObserver`
  before the next script runs, and one whose `load` handler runs at once by a listener ahead of the page's.
  Everything it relies on is taken before the page runs. Measured with a probe page that makes or reaches frames
  22 ways and reads the constructors from each, at once and three seconds later, and with scripts inside
  `srcdoc` frames that report on themselves: before, every frame gave a working constructor and a capture
  showed STUN packets leaving; with `addDocumentStartJavaScript` alone, all but the loaded `srcdoc` frames still
  did; after, none did and the capture showed none.
- **What fails closed.** The script can only seal a frame it can reach, and the one frame in a page it cannot reach
  is one whose `sandbox` puts it in an origin of its own. So no frame is given a sandbox: the attribute is taken off
  anything before it is put in the page, `setAttribute`, `setAttributeNS`, `toggleAttribute`, `setAttributeNode`,
  `setNamedItem` and the `sandbox` property ignore it, and the list of flags the page is handed changes nothing; a
  frame the sweep still cannot reach, such as one the parser made with a sandbox, is taken out of the page (so is a
  frame left on an error page by a blocked address, which shows nothing anyway). Markup that would make a shadow
  root from a script is read as plain markup, so a script cannot hide a frame in a closed one: `setHTMLUnsafe` and
  `Document.parseHTMLUnsafe` where the engine has them (WebView 113 has neither), a `DOMParser` asked to
  `includeShadowRoots`, which WebView 113 has, and `document.write` (below). Measured on the emulator (WebView
  113) with the probe above extended by 15 sandboxed frames that report on themselves (in the page's markup, in a declarative shadow root in it, by
  `setAttribute` with and without `allow-same-origin`, the property, an attribute node, its list of flags, after
  insertion, removed after insertion, by `innerHTML`, by `setHTMLUnsafe`, by `document.write` into a shadow root, by
  a `DOMParser` shadow root, and with a `javascript:` address from script and from markup). With the web view as
  shipped, `addDocumentStartJavaScript` already reached every sandboxed frame that loaded: `LEAKING: 0 of 61` before
  and `0 of 59` after, and a capture showed no STUN packet and no lookup of the STUN server. With the start script
  in the page alone, as on a web view without `DOCUMENT_START_SCRIPT`, the sandboxed frames were the gap: 12 of 61
  before, every sandboxed frame without `allow-same-origin` able to make a peer connection; 2 of 59 after.
- **Declarative shadow roots.** The parser makes a shadow root from `<template shadowrootmode>` without any script
  being asked, so the sweep neither sees it made nor looks inside it, and a frame there (in a closed one, a sandboxed
  frame above all) was out of its reach. Three things close that. `CanvasWebPolicy.document` puts the page, and a
  drawing, through `CanvasShadowRootTransformer`, which renames `shadowrootmode`, `shadowroot`,
  `shadowrootdelegatesfocus`, `shadowrootclonable` and `shadowrootserializable`, in any case, wherever an
  attribute's name can begin and end, to `data-hearth-…`: the template stays an inert template. It does not read
  the markup as the parser does, so it also renames the words where one stands alone in the page's text; one too
  many does no harm. The start script makes `document.write` and `writeln` do nothing, since a name split between two writes
  cannot be renamed reliably. And its
  sweep keeps every open shadow root it comes across, whoever made it, and watches it as it does one a script made;
  since a frame in a shadow root is not among the page's frames by index, a frame the sweep finds anywhere, or whose
  window is asked for, is sealed then and there. Which other ways make such a root was measured in Chromium (desktop
  157, with the network shut off) and in WebKit: `document.write` and `open` made one (one split between two writes
  too), as did `setHTMLUnsafe` and `Document.parseHTMLUnsafe`, which were already covered;
  `Range.createContextualFragment`, `DOMParser` (asked to include shadow roots or not), `innerHTML`,
  `insertAdjacentHTML` and `execCommand("insertHTML")` made none, and `setHTML` left no frame. With a probe page
  making frames in shadow roots those ways and the script in the page, the script as it was left every one of them
  working; after, every frame was sealed and no write made a root. Not yet measured on the emulator.
- **What is not shut off.** The two left above, a sandboxed frame in a closed declarative shadow root in the
  page's markup and one written by `document.write`, are now kept from being made (not yet measured on the
  emulator). A closed declarative shadow root can still be made by a frame's own document, a `srcdoc` whose
  markup hides the attribute's name behind character references, say, and a sandboxed frame inside it cannot be
  found to be removed; where the web view has `DOCUMENT_START_SCRIPT` the script still runs in it. Checked with a
  packet capture on the emulator (WebView 113): a page can still cause a DNS lookup with `<link rel="dns-prefetch">`, and a lookup and a
  bare connection with `<link rel="preconnect">`. `android.webkit` and `androidx.webkit` have no setting for
  either, and nothing known closes them. No load succeeds through either, but each can carry data out of a page.
  The frame sealing is a script that stands between the page and the engine rather than a rule the engine
  enforces: it covers every way to make or reach a frame that the probe tried, but a way it does not intercept
  (firing a frame's handlers inside a shadow root, or a newer API) would reopen it. So a page should not be
  thought of as sealed.

## Sharing a chat as a file

**Share** in the chat's menu offers **Text** (the chat as Markdown, as before), **PDF** and **Web page**
(`ChatShareMenu.kt`). The page is the iPhone app's, element for element: `ConversationHtmlExporter` writes the shown
thread as one page that holds its own styles and pictures and asks for nothing from anywhere, with replies laid out
by `MarkdownHtmlTransformer` from the same blocks and inline styling the chat reads. Everything in a chat is
untrusted, and the file is opened by other people: every word and every attribute is escaped a code unit at a time
(`htmlEscaped`), a link is one only where `SearchSource.isWebLink` says so, a picture is written in only if it is
Base64 and nothing else, and at most 15 MB of pictures go into one page. The file is named by `ExportFileName`.

`ChatFileInteractor` makes the file from a `ChatFileProvider`, whose `live()` is in `integrations/ChatFiles.kt`.
A PDF is the same page printed by `WebPagePdf`: a web view that is never shown, with scripts off, no network, no
files, every navigation refused and half a minute to load, written through the web view's own print layout so that
sheets break where a printer would break them. That layout answers only to classes made inside `android.print`,
which is why `android/print/PrintResults.kt` sits outside `app.hearth`; it holds nothing else. The print is asked
for at 72 dots to the inch, a dot to a point: some web views take the blank edge in dots for one in points, and at
600 the edge is wider than the sheet and the web view never answers. The file waits in
`exports/chats/` in the cache, alone in a folder with a made-up name, and is lent through the app's file provider.
The folder is kept by `ChatFileFolder`, which knows files and nothing else of the phone. A web page is written to
its file piece by piece and is never held whole; a page to print is handed to the web view as one text, so on a
phone with little memory it holds fewer pictures (a sixteenth of the app's memory, 15 MB at most). A line of a
reply longer than 20,000 characters is written as it stands, with no styling read, the making is given up between
messages and blocks, and a chat too much for the phone (`StackOverflowError`, `OutOfMemoryError`) fails like any
other in `ChatFileInteractor`. The folder is emptied before each file is written and with everything else on erase. Android does not say when a
share has ended, so a file handed to the share sheet stays until then; one the sheet could not open for, or one
whose chat was left while it was being made, is removed at once (`ChatPresenterExport.kt`).

## Undo, unsaved changes and drafts

**Deleting a chat or forgetting a memory can be undone.** The delete is held back, not carried out and restored:
`UndoPresenter` (in `shared`, owned by the coordinator and handed to the drawer, chat and settings presenters) hides
the item while a snackbar offers Undo, and carries the delete out through the store only when the snackbar's time is
over, when another delete is held, or when the app leaves the screen. So an undone delete never reached the disk or
sync, and a chat brought back leaves no tombstone on the hub. The views leave the held item out of their lists with
`withoutHeld` and `withoutHeldMemory`. Undoing a delete made from the chat's own menu opens the chat again. Erasing
lets go of whatever was held.

**Leaving an editor with changes asks first.** The project editor (by its close button or back) and the task editor
(by back) ask "Discard changes?" when the draft
differs from how it opened (`ProjectViewModel.hasChanges`, `TaskDraft.differsFrom`); space typed round a name is not a
change. Nothing moves until the user answers.

**Each chat keeps its own draft.** What was typed and not sent stays with the chat it was written in
(`ChatPresenter.drafts`, for as long as the app runs), so it does not follow the user into the next chat; a new chat
starts empty. A message being edited is not kept as a draft. The iPhone app does the same.

**Back is predictive.** The app opts in to `OnBackInvokedCallback`. The drawer and the sheets are Material's and follow
a back gesture themselves; the settings and the canvas follow it through `PredictiveBackHandler` in `RootViewBack.kt`,
drawing the page a little smaller or lower as the gesture is made, and go back only when it is let go. A voice
conversation ends on back at once. In the drawer, back inside a project's chats first goes up to every chat, and only
then closes the drawer.

**The conversation runs beneath the header and the composer.** `ChatLayout` in `ChatScreen.kt` gives the conversation
the whole of the chat's room and floats the header over its head and the composer, under any error, over its foot;
replies scroll on beneath both and fade into the paper there. It measures the composer first, then the error and the
header where they fit, and tells the conversation how tall they are: `MessageList` adds those to its content padding,
so its first and last lines stop clear only once scrolled to either end, and the greeting of an empty chat is
centred in the room between them. The foot's padding changes as the composer grows a line, takes an attachment or
gains the error above it; the keyboard shortens the chat's room instead (`RootView` holds the chat above it and the
navigation bar). Either leaves a list that was at its end with further to scroll, and a list that is following
(`ListFollowing`) goes to its end again, so the latest reply rises with them. A conversation shorter than the screen
begins at the top, beneath the header, and grows downwards; only one longer than the screen opens at its latest
message. The composer and the error stop
touches on themselves; the fade beside and above them does not, so the conversation scrolls from there too.

**The composer.** At rest it is one row and its field says what can be done with it: "Type or hold to talk", or
"Reply or hold to talk" once the chat has begun. Opened out to be written in, it asks "How can I help you today?" in a
chat with no messages and says "Reply" in one that has begun; research and picture mode keep words of their own in
both states. `composerPlaceholder` in `ComposerPlaceholder.kt` makes the choice from plain values. The plus button
opens a small menu anchored to it (`AttachmentMenu.kt`), which opens upwards over the composer: Camera (on a phone
with one), Photo library and Add files; then Make a picture (where there is a picture server), Schedule a task and New
project; then Research (where there is a search address) and Read replies aloud (where replies can be spoken), each
with a tick at its end while it is on. `attachmentMenuGroups` decides what is offered; every row closes the menu and
then acts. The model's chip (`ModelChip.kt`) is quiet: filled with `bubble`, the model's name in `ink` and the effort
in `mute`.

**Android's own patterns, in Hearth's colours.** Where the iPhone app has its own idiom the Android app uses
Material's: ⋮ for a menu; bottom sheets with a handle, a title at the leading edge and no close button (with one
exception: the sheet that shows code full size has a close button, since a drag down on the code scrolls the code);
full-screen
editors with the close button at the start of a top app bar and Save at its end (the project editor, and the task
editor, whose Save the settings screen's bar carries); labels inside the fields with help as supporting text; exposed
dropdowns for one choice of a list; settings rows with how things stand beneath the title and no arrow; a top app bar
tinted once the page scrolls under it; dialogs with a short headline and the explanation in the body. Pages of the
settings move along Material's shared x axis, and the chat, the settings and a voice conversation give way to each
other by a fade through (`HearthMotion.kt`); Compose plays both at the phone's animator duration scale. Times follow
the phone's 12- or 24-hour clock and its language's patterns: the domain takes a `TaskTimeFormat` the app makes from
the phone (`rememberTaskTimeFormat`), so it stays free of Android. The time picker can be switched to typing. Copying
shows "Copied" below Android 13, which shows nothing by itself.

**A keyboard and a mouse.** With a hardware keyboard Enter sends and Shift with Enter is a new line (`composerKey`);
the on-screen keyboard's Enter is left a new line. Ctrl and N starts a new chat (`MainActivity.onKeyShortcut`), and
the phone's shortcut list names both. Photos, PDFs, text files and words dragged onto the composer go the way things
shared from another app go (`takesDrops`, then `AttachmentLoader.shared`).

## Profile, and erasing everything

**The names are settings.** `ServerSettings` keeps the full name and the nickname as they were typed, and its
`profile` gives a `UserProfile` with them tidied into names: trimmed, on one line. Everything that uses a name
goes through `UserProfile` (the initials on the avatar, the name in the greeting, the line in the prompt), so a
space typed at the end of a name is not taken away under the cursor. The instructions are the same
`customInstructions` setting they always were, on the profile page. The profile page holds only the photo, the
names and the instructions; the follow-up questions switch is in the Chats group and erasing is last on the list.

**The photo is a file.** `ProfileStore` holds it and `ProfilePhotoProvider` keeps it as `Profile/photo.jpg` in the
app's private files. `ProfilePhotoLoader` in `integrations` makes it from the picture the user chooses: the
middle square, 320 pixels each way, as a JPEG.

**What the model is told.** `PromptBuilder` adds one line saying who the user is, before their instructions, and
adds it in a private chat too: the name is a setting, not a memory. Quotation marks in a name are made into
apostrophes and the name is kept to one line, so that it cannot pass itself off as anything else.

**Erasing.** `EraseInteractor` erases the chats, the projects, the memories, the scheduled tasks and the profile photo, each through
the store that keeps it, after sync has been stopped and forgotten, then what the app keeps outside the stores (a photo taken for a message, a picture lent
to another app, a memory file set aside), and the settings last. If anything fails, the failure is passed on
with the settings still in place, so the user can try again. The settings presenter stops whatever the chat is
doing first, through a closure the coordinator gives it, so that no reply is written back after it was erased.
The coordinator then puts the app back as it first opened.

## Saved prompts, personas and the lists they share

Memories, saved prompts and personas are each a short list in one JSON file, and share what a list needs:
`ListDataProvider` (load and save, with `memories`, `prompts` and `personas` naming the file), `ListWriter`
(one write at a time, the newest list last) and, for the two the user names, `SavedListStore` with the rules of
`SavedItemRules` (a name, a text, no two names alike, a most). `SavedPrompt.kt` and `Persona.kt` are thin over it.
In the settings both pages are one shell, `SavedListPage`, over one editor, `SavedListEditor`.

- **The / menu** is drawn inside the composer from the draft itself (`PromptMatcher`), so there is no open or closed
  state to keep. Choosing a prompt writes it into the draft; one with blanks (`PromptBlanks`, `{{name}}`) asks for
  them first, and `{{clipboard}}` is read only if it is used. Actions are in `ChatPresenterPrompts.kt`.
- **A persona** is copied into the chat when chosen (`Conversation.persona`), so changing it later changes no chat.
  Its model and effort are the chat's own for as long as it is open and never touch the saved settings
  (`ChatPresenterChoices.kt`).

## Learning from a chat, and tidying memories

Both are one plain request to a model, with what it is shown fenced as material (`PromptBuilderMemoryNotes.kt`),
and both read its answer strictly (`MemoryLessons`, `MemoryTidy`): anything that is not a note is dropped.

- **Learn from this chat** (`ChatPresenterLearning.kt`) is offered only where a reply may remember
  (`ChatInteractor.carriesOutsideText` closes memory to a chat with a file, a photo, web results, a project with
  reference files, or one that was imported). One request a chat; it is given up when that chat is deleted or
  everything is erased. What came of it is a `MemoryNotice` under the latest reply.
- **Tidy memories** is `MemoryTidier`, a small state holder of the settings presenter. The proposal is shown for
  approval and applied by `MemoryStore.replace` as one change: all of it or none.
- **How it stands** is said with one type, `Outcome`, and drawn by `OutcomeLine`; the import below uses the same.

## Importing chats

`ChatGptExport` (data) reads `conversations.json` one chat at a time with the JSON library's own stream reader, so
the file is never held whole; `ChatGptImport` (domain) takes the path last shown from each chat's tree, keeps what
the user and the assistant wrote as text, and names each chat and message from the export's own identifiers
(version 5, SHA-1, as the iPhone app does) so that the same file read twice, on any device, makes the same chats.
`ChatImportInteractor` reads off the main thread and adds through `ConversationStore.addImported`, which tells
sync once. An imported chat carries `isImported`, on disk and on the wire, and is closed to memory. How much is
taken follows the memory the app may use (`Runtime.maxMemory`): a file may be as large as that, never more than
400 MB, and the text kept from one reading is at most an eighth of it in characters, the rest being left for the
next time the file is chosen, as the chats beyond 5,000 are. Running out of memory while reading is reported as a
file too large. Erasing everything gives up an import under way first (`ChatImporter.settle`), so none of its chats
is written afterwards.

## The welcome tour

`TourRules` decides once, when the saved chats have been read: a new install (no note, no chats) is shown the
tour, someone with chats has it noted as seen, and the sample data keeps it away. The note is `TourPreference`,
kept apart from the settings so that erasing everything does not bring the tour back. `TourPresenter` waits
while the app is locked or something is over the chat; the coordinator (`AppCoordinatorTour.kt`) offers it
again each time that changes, and opens it over the settings from its row there.

## The greeting

An empty chat opens with a short line chosen by `GreetingPlanner`: one of a few kinds, by the time of day or the
day of the week, and by name when a name is known. The seed is made from the chat's identifier, so one chat
keeps its line and the next new chat is likely to get another. The name is the nickname, failing that the first
word of the full name, failing that one found among the memories by `UserNameFinder`; a private chat uses no
memories, so there it comes from the profile alone. `chat/ChatGreeting.kt` puts the planner's choice into words.

## Notifications

There are two kinds, each with its switch on the notifications page, and both are made on the phone; nothing comes
from a server but what sync brings.

- **A reply or a picture finished while the app was not on screen.** Nothing runs in the background for it. The chat
  presenter, which is already running the reply, asks `ReplyNotificationPlanner` when the turn ends and posts through
  `NotificationProvider`.
- **A scheduled task's answer arrived** (below): `SyncInteractor` tells `didReceiveTaskChats` of chats with a
  `taskId` that this device never held, never on first contact with a hub, when everything there arrives at once.
  `TaskChatNotifier` (in `sync/`) asks `TaskNotificationPlanner`, which says nothing while the app is on screen or
  the switch is off, and posts a reply's notification: the chat's title and the start of the answer.

- The planner says nothing while the app is on screen, while the switch is off, and for a turn that failed or
  came to nothing. For a private chat it gives only `Discreet`: the app's name and "A reply is ready."
- When the app *is* on screen the same moment is felt as one haptic instead, and never while a reply streams.
- Each kind has its own channel in the phone's settings, `replies` and `tasks`, so either can be silenced there
  alone. `NotificationProvider.isKindAllowed` asks whether a channel is on.
- Leave to notify is asked for by the notifications page, and only when the switch is turned on. A refusal is kept
  as the user's wish, but the switches and the settings row show the truth ("Off — blocked in phone settings",
  worked out by `notificationsRowStatus` and `isNotificationShown`), and a notice leads to the phone's page for the
  app, or for the one channel that was turned off.
- A notification carries its chat's identifier. Tapping it starts `MainActivity` with
  `app.hearth.action.OPEN_CHAT`, and the coordinator opens that chat, reading the chats from disk first if the
  tap is what launched the app.

## Scheduled tasks

A task is a question and a schedule. The user's Hearth Hub asks a cloud model at that time, searching the web first
if asked to, and files the answer as a new chat in the user's account, which every device gets through sync. The
app only makes, changes and deletes tasks and shows what they filed; it runs nothing itself. It mirrors the iPhone
app, with the same wording.

- **The model.** `ScheduledTask`, with a `TaskSchedule` that is `Daily(time, timeZone)`, `Weekly(time, weekday,
  timeZone)` (1 for Monday) or `Once(atSeconds)`. `TaskSchedule.summary` gives the parts of its description (the time
  as `7:30`, the weekday's name, a date as `20 Nov`), and the app's three templates make "Every day at 7:30", "Every
  Friday at 18:00" and "Once, 20 Nov at 9:00". `lastRunAt` (seconds since 1970) and `lastRunFailed` are written by
  the hub and reach the app as remote changes; the app sends them back as it received them.
- **Kept** by `TaskStore`, one JSON file a task in `Tasks/`, read by `SavedDataLoader`, erased with everything else,
  and synced exactly as projects and memories are: kind `task`, a lowercase UUID, stamps, tombstones, the journal and
  unknown fields (`TaskBodyDto`, `taskFrom`, `taskBody`). A task whose schedule this app cannot read is passed over
  and left on the hub as it is. The wire body is pinned by `Spec/wire/task.json` and `task-weekly-run.json`.
- **The chats it files** carry `taskId`. The shared wire examples still count it among a conversation's unknown
  fields, so `ConversationBodyDto` leaves it out: `SyncWire.taskId` reads it from the body into
  `Conversation.taskId`, it is kept among the unknown fields as any other, and `conversationJson` writes it back from
  the conversation too, so a hub that is new to this device still gets it. The chat list and the chat's header show
  "Scheduled task" under such a chat.
- **Automatic or cloud.** The editor offers "Automatic" first (wire value `auto`, the default, which leaves the choice to the hub), then the chat server's models whose names end in `:cloud` or `-cloud`, in any case
  (`TaskModels`), and says so when there are none.
- **The pages** are the settings presenter's (`SettingsPresenterTasks.kt`, `TasksPage.kt`, `TaskEditorPage.kt`): the
  list, each task with its schedule, its last run and a switch; and the editor over a `TaskDraft`. A task is saved
  with the device's time zone. Tasks need sync: without it the page says so, leads to the sync page, and Add is off.

## When sync runs

`SyncScheduler` runs one sync at a time, and a request made during one runs one more after it:

- once the saved data has all been read, and each time the app comes back to the front;
- every 60 seconds while the app stays in front with sync on, so that another device's changes show without asking.
  These quiet passes stop when the app leaves the front or sync is turned off; one that falls due while a sync runs
  is skipped, never queued (`foregroundIntervalMillis` can be changed for tests);
- a few seconds after a change made here (`debounceMillis`), so a burst of changes is sent together;
- at once when sync is turned on, when a token is saved, and when the address points at another hub, while sync is
  on; and when the user asks;
- in the background, through `BackgroundSync`: a periodic `JobScheduler` job (no WorkManager), needing a network,
  every fifteen minutes at best, persisted across a restart. The coordinator schedules it when sync turns on and
  cancels it when sync turns off or everything is erased. `BackgroundSyncService` asks the application
  (`BackgroundSyncHost`), which asks the coordinator: it waits until `SavedDataLoader` has finished (starting the
  process for the job starts the reading as at any launch), and syncs only if every store was read and sync is on,
  joining a sync already under way rather than starting another.

Guards within one sync, the iPhone app's own:

- **Each change is weighed as its turn comes.** A page of up to 200 changes is planned at once for its cursor, but
  applying takes time, so `pull` asks `SyncPlanner.decide` again for each item just before carrying it out. A chat
  renamed, or begun to be written to, while earlier items were applied is then kept or put off, not overwritten,
  and the cursor stays before an item that must now wait.
- **A memory from another device is added to the list as it now is.** `MemoryStore.applyRemote` changes the list
  before it waits for the write, and undoes the change if the write fails, so a memory saved here meanwhile is not
  lost.
- **The same memory from two devices is kept once.** Devices used apart may each have remembered the same fact
  under its own identifier. `MemoryStore.applyRemote` compares as the ledger does (`MemoryLedger.isSameFact`,
  whatever the case or accents) and keeps the one whose identifier sorts first, which every device and the iPhone
  app work out alike: the other is passed over when it arrives, or, when it is the one held, forgotten as a
  deletion sync hears of, the arriving one taking its handle.
- **An item too large for the hub** is remembered at that version (`SyncStore.tooLarge`, for as long as the app
  runs and the hub stays the same) and not built again until it changes.
- **The journal is written every 25 uploads** and at the end of a sync, not after each item.

## Hold to talk

Holding the resting, empty composer dictates into it. The account of a press is `HoldToTalk` in `chat/`, a value
with no behaviour beyond its own steps (`pressed`, `begun`, `hearing`, `released`), tested by itself. The
presenter does the listening (`ChatPresenterDictation.kt`), and the touch itself is told apart from a tap in
`HoldToTalkRow.kt`.

The rule that matters: **the recogniser is never left listening with nobody holding on.** Three things keep it:

1. The press is noted before anything is waited for. A finger that lifts while leave to use the microphone is
   still being asked marks the press as no longer wanted, and the recogniser is then never started.
2. From the moment the presenter decides to listen, a release finds a recording to stop. The live
   `DictationProvider` remembers a stop that arrives before its recogniser exists, and does not set it listening.
3. A recogniser that has been asked to stop and has not let go within a few seconds is cut off.

The words wait in the press until it ends, then go into the draft; nothing is sent. The dots in the recording row
follow the level the recogniser reports (`VoiceLevelMeter`, `VoiceLevelDots`).

A finger counts as holding once it has rested for 180 milliseconds (`HOLD_DELAY_MILLIS`), as on the iPhone. The
iPhone app also readies its recogniser as the finger lands; here nothing is readied ahead. Making a
`SpeechRecognizer` costs next to nothing, and what takes the time, binding to the phone's recognition service, is
done only by `startListening`, which also opens the microphone, and that must wait for the hold.

## Voice with the camera

A voice conversation may have the camera on. While it is, each spoken turn is sent with one still picture taken as
the words end. No video is recorded or sent. It mirrors the iPhone app, account for account.

- **The provider.** `CameraProvider` in the domain is a class of closures: ask for leave, start facing one way,
  stop, flip, take one frame, and say what cameras there are. `CameraProvider.live` in `integrations/Camera.kt` is
  backed by `DeviceCamera`, which works the platform's own camera API (Camera2) with no library added. While the
  camera is on, the only thing it feeds is the live picture on screen; a still is one capture of its own, asked
  for when a turn ends, delivered as a JPEG, and no sound is made for it. Every step runs on the camera's own
  thread, one at a time. Turning it off closes the camera device, which is what puts the phone's indicator out.
- **The live picture** never passes through the domain. `VoiceCameraCard` holds a `TextureView` and tells
  `DeviceCamera` when it has somewhere to draw and when that has gone; the camera carries on without it, as it
  must while the phone is turned round and the screen is drawn afresh. The view lets go of its surface the moment
  it goes: a surface kept after its view has gone is drawn into with nobody taking the pictures away, and a
  camera held up like that takes many seconds to close. `CameraGeometry` holds the sums, apart from the camera so
  that they can be tested: which sizes to ask for, how far a still must be turned to be upright, and how the live
  picture is scaled and turned to fill its card unstretched whichever way the phone is held.
- **The account.** `VoiceCamera` is the pure state, kept on `VoiceViewModel`: off, asking, starting or on, which
  way it faces, and why it is off if the user would expect otherwise. Each step returns the account as it then
  stands, or `null` when the step does not apply. Every attempt to turn the camera on is numbered, and each step
  of it is checked against that number, so an attempt overtaken by the screen closing, the app leaving the front
  or another tap can never leave the camera running. `VoiceCamera.control` says whether the button is hidden (no
  camera), disabled (the chosen model cannot see; the screen says so, and no other model is chosen for the user)
  or enabled.
- **Leave.** Only a screen can put the phone's question to the user, and the presenter must not know the screen.
  `CameraLeave` stands between them: the voice screen lends it a way of asking for as long as it is showing, and
  the provider's `requestAuthorization` waits on it for the answer. Leave is asked for only when the button is
  first turned on. A refusal leaves the conversation as it was and shows a `HearthPermissionNotice` that leads to
  the phone's settings for the app.
- **When it stops.** By its button, by the conversation ending, by the screen leaving for any reason
  (`closedAction`, and the coordinator when it puts the conversation away), and by the app leaving the foreground:
  the screen passes on `ON_PAUSE` as covered and `ON_STOP` as off the screen. The phone's own question about the
  camera also covers the app, so an attempt that is only asking is left to finish unless the app goes off the
  screen altogether. Turning the phone round is none of these, and the camera stays as it was. It is off, facing
  away, each time a conversation opens, and stays off after the app returns.
- **The picture.** When the listener hears the end of a turn, the loop asks for one frame before anything is
  sent. The frame goes through `AttachmentLoader.frame`, the same decoding, shrinking and squeezing an attached
  photo is given, and is handed to the chat with the words (`ChatPresenter.submitSpoken`), where it is an ordinary
  entry in `Message.images`: shown on the user's message, saved with the chat, sent to the model, and closing
  memory, in a private chat as in any other. A frame that cannot be taken or read, or that is ready only after
  the camera was turned off, means the turn goes without one.
- **Camera, in the + menu, needs the same leave.** Once an app declares that it uses the camera, Android lets it borrow the
  phone's camera app only if it has leave to use the camera itself. The composer's Camera row therefore asks for
  that leave the first time, and says where it is given if it is refused.
- **Trying it on an emulator.** An emulator's recogniser hears nothing. A debug build looks for a file named
  `voice-script.txt` among the app's own files; if it is there, a scripted listener takes the recogniser's place
  and hears the words in the file once, twenty seconds after listening begins, and the voice says nothing and asks
  no speech server. With an empty file it hears nothing. The code is in `app/src/debug` with a twin in
  `app/src/release` that changes nothing, so it is in no build that ships.
- **Sample data for pictures.** In a debug build,
  `adb shell am start -n <application id>/app.hearth.MainActivity --ez hearth_screenshots true` fills the app with
  tidy example chats, a project, memories, scheduled tasks, a canvas piece and a research report, a stand-in model
  list (`gemma4` and two `:cloud` models), placeholder addresses such as `https://my-server:11434` and a person
  called Sam (`Showcase.kt`). It leaves a `showcase` file among the app's files; while that is there the model list
  is the stand-in one, a sync touches no hub, a key for the cloud plan counts as saved with a sample of its usage
  (the cloud service is not asked), and the window may be captured with the lock on. Clearing the app's
  storage (`adb shell pm clear`) or uninstalling it ends it; the in-app Erase does not.
  The release twin hands everything back unchanged and ignores the extra.

## Haptics

Every haptic goes through `Haptics` in `designsystem`, which the switch in Settings silences. A button calls
`Haptics.play(kind)`; a screen hangs `HapticEffect(kind, trigger)` on a value that changes; `HapticsHost`, placed
once by the window, gives `Haptics` a view to play through. Kinds are named for how they feel (`LIGHT`, `SOFT`,
`SELECTION`, `SUCCESS`, `WARNING`, `ERROR`), not for what caused them. The phone's own touch feedback setting is
respected, since the taps are played through the view.

## Adding a screen

1. **Domain first.** Add the models, and an interactor or store if there is logic or shared state. Reach the
   outside world through a data provider. Test it on the JVM.
2. **Make a package** under `app/hearth/` named for the feature.
3. **Presenter.** A class taking a `CoroutineScope` and its dependencies. Give it a `StateFlow` of an immutable
   view model, `…Action` methods, and a `…PresenterDelegate` interface for anything that leaves the screen.
4. **Screen.** A `@Composable fun …Screen(presenter, modifier)`. Style it only from `HearthTheme` and the
   components in `designsystem` (see [DESIGN_SYSTEM.md](DESIGN_SYSTEM.md)). Put every string in
   `res/values/strings.xml`.
5. **Coordinator.** Create the presenter in `AppCoordinator`, set its delegate in `start()`, implement the
   delegate, and add a case to `Screen`.
6. **Root.** Draw the screen for that case in `RootView`, and say what the back button does while it shows.

## Kept in step with iOS

The iPhone app is a separate code base that must behave like this one. What the two have to agree on is written down
as data in the iPhone repository's `Spec/` folder (its `README.md` says how it is laid out and how to add to it).
`tools/sync-spec.sh` copies it into `domain/src/test/resources/spec` (vectors and wire examples) and
`data/src/test/resources/spec` (wire examples); `SpecPromptTests`, `SpecTextTests`, `PassageFinderTests` and `SpecWireMappingTests` in the
domain and `SpecWireTests` in the data layer read the copy, and `SpecCopyTests` fails while it differs from
`../Hearth/Spec`, and is skipped where that folder is not there. Hearth Hub round-trips the wire examples. So far
the vectors cover pure functions only, and they settle these:

- **Search by meaning** follows the iPhone app's rules and its file layout; the two differ only where the platforms
  do. A chat's stamp is its `modifiedAt` in milliseconds, not a date. A message's length is counted in code points
  (`firstCodePoints`), as the search by words counts it here. The reading is held back by Battery Saver where the
  iPhone app asks about Low Power Mode. A cancelled reading or search ends by the coroutine's cancellation and not
  by a value returned.
- **The date** in the system message and in every research prompt is `PromptBuilder.dateText`: English, weekday
  day month year with no commas (`Monday 16 November 2026`), whatever the phone's language, in its time zone. Both
  builders take a `timeZone`, the phone's by default, so the tests can fix it.
- **The tools** are explained in the system message memory first, then search.
- **The search query** (`PromptBuilder.searchQuery`) is the latest user message on one line, blank lines left out,
  joined by single spaces, cut to `MAXIMUM_SEARCH_QUERY_LENGTH` (200); white space alone is no query.
- **A memory** is refused as already saved when one is the same whatever its case or accents: both are taken apart
  (NFD), their combining marks dropped and the rest lowercased (`Locale.ROOT`) before they are compared.
- **Titles.** A provisional title is `provisionalTitle`, the first `PROVISIONAL_TITLE_LENGTH` (48) characters; a title
  typed by hand, in the drawer or the chat's menu, goes through `renamedTitle`, trimmed and cut to
  `MAXIMUM_RENAMED_TITLE_LENGTH` (80); a title a model wrote goes through `generatedTitle`, its first line that is not
  blank, unwrapped, cut to 60.
- **A task's chat.** `taskId` on a conversation is read and written by name (above), since the wire examples still
  list it as an unknown field of a schema 1 conversation.
- **What a chat carries beyond its messages** is read, kept, saved and written back under the same names, each left
  out where it is absent: a message's `contextSummary` and its `bookmarkedAt` (`MessageBookmarkTests`), the `modelId`
  and `statistics` of a reply and of each of its other attempts, a conversation's `persona` and its `branches`
  (`WireParityTests`). A persona's role is told to the
  model (`PromptBuilder.personaPart`); choosing or editing one is not built here yet.
- **Summarising a long chat** uses the iPhone app's figures and words: `ChatCompactor.MAXIMUM_TOKENS` (24,000),
  `MAXIMUM_TAIL_TOKENS` (8,000), three quarters of what the model can take where that is less, the same prompt and
  the same introduction of the summary in the system message, and a summary cut to `MAXIMUM_SUMMARY_LENGTH` (6,000).
- **The versions of a chat** are numbered by when their first message was written, then by identifier, compared in
  capitals as the iPhone app writes them, and at most `MessageVersions.MAXIMUM_COUNT` (10) are kept at one point.
- **Limits count characters as each platform sees them.** Every limit on text (a title, a rename, a memory, a file,
  a page, a query, a name typed in Settings) is applied with `String.clipped` (`TextLimit.kt`), which counts UTF-16
  units, as `take` does, but never ends between the two halves of a surrogate pair, so an emoji is never cut in
  half. Swift counts whole characters, so an emoji with a skin tone or a letter with a combining accent is one
  there. The same long text may be cut at a different place on each; no attempt is made to make the counts agree.
- **Passages of long files.** `PassageFinder` is the iPhone app's step for step: the same passage length, the same
  common words, the same scoring summed in the same order, and equal scores settled by place, so that both choose the
  passages `passages.json` says. Lengths count UTF-16 units here and whole characters there, and a word is made of
  what `Char.isLetterOrDigit` takes for a letter or a digit, so the two can cut or choose differently in text with
  emoji, accents written apart or letters beyond the basic plane. A passage cited on one and opened on the other may
  so not be found at its ordinal; the sheet then shows the stored beginning. Here it says the passage was not found
  in the file as it is now (`file_source_elsewhere`) and keeps "no longer in the project" for a file that has gone;
  the iPhone app has the one note for both, until it follows.
- **Searching the chats** follows the iPhone app's rules and constants, and its tests are the iPhone app's. Three
  things follow from how each platform sees text. Text is folded here by `TextFolding`, written to give what
  Foundation's `folding(options:)` gives: checked against it for every character up to U+2FA1F, it differs only for
  about a hundred letters whose capitals the two runtimes' Unicode tables do not both know. A snippet's 12 and 120
  count characters as a reader sees them on both (here by `java.text.BreakIterator`, whose rules for emoji joined
  together vary with the Android version), while the places of its matches count UTF-16 units here, as Compose's
  `AnnotatedString` needs, and whole characters there. A search that was overtaken ends by being cancelled here,
  where there it returns nothing. And `MarkdownPlainText` finds a table's rule in two steps where iOS has one
  pattern: the same lines are found, but a long line of dashes that ends in a word no longer takes minutes to read.
- **Code colouring.** `CodeHighlighter` is the iPhone app's rule for rule: the same families of languages, the same
  reserved words, the same 20,000-character limit, and the same tests. Two things follow from how each platform sees
  text. The limit counts UTF-16 units here and whole characters there. And Swift reads a letter with an accent written
  apart as one character, where this reads the code a code point at a time and takes such an accent as part of the
  word before it; so the two can differ only on code that hangs a combining mark on a quote or a digit.
- **Cloud providers** keep the iPhone app's rules, which are not yet in `Spec/`: the tests named in "Cloud
  providers" above are ports of its own. A model's identifier (`provider::name`), the providers' addresses, the two
  wire formats, the errors, the address rule, the fallback and side-request rules and the words on the pages are the
  same. What differs is the platform's: keys are sealed by the keystore and not kept in a Keychain, so the footer
  says so; there is no first-launch mark, since removing the app empties the keystore; the lists are asked for as
  the Cloud providers page opens, there being no pull to refresh; a model list waits thirty seconds for an answer;
  and a numeric host is rewritten to the address it stands for before the request is made.
- **The canvas start script** does three things the iOS one does not, each a Chromium matter: it has `sendBeacon`
  answer that nothing was sent (on iOS the content rules block a beacon like any other load, so nothing leaves
  either way); it replaces `Document.parseHTMLUnsafe` only where the engine has it (iOS puts it in place always,
  the stricter choice); and it keeps a `DOMParser` from being asked to `includeShadowRoots`, an
  option WebKit's parser does not have. The reasons are also beside the iOS script.

## Building and checking

```sh
./gradlew test lintDebug detekt assembleDebug
```

`test` runs the domain and data modules' tests and the app's for both build types. Continuous integration
(`.github/workflows/android.yml`) runs the same checks for the debug build on every push and keeps the lint
report. It needs no `local.properties`: `app/build.gradle.kts` reads that file only if it exists, and each key
falls back to an empty address or the default application id. `app/lint.xml` silences one warning found in a
library, not in the app's code.

**Size limits are enforced.** `detekt` runs detekt on every module with `config/detekt/detekt.yml` (160 characters
to a line, 50 lines to a function, 250 to a class, five parameters to a function) and the root build's
`checkSourceFiles`, which holds a source file to 400 lines (a test file to 600) and forbids `print`. Every finding
fails the build, and nothing is baselined. Something over a limit is split by what it does: a presenter into
extension files, a screen into smaller composables in the same file or one beside it (`MessageSection.kt` with
`ReplyFooter.kt` and `UserMessage.kt`, `ComposerFooter.kt` with `ComposerField.kt`), a long script into a file of its
own (`CanvasStartScript.kt` beside `CanvasWebPolicy.kt`). A suppression is for where the split would be the worse
code, and says why on the line above it.

The app is launched through `app.hearth.MainActivity`. That name, the intent actions
`app.hearth.action.VOICE` and `app.hearth.action.NEW_CHAT`, the shortcut id `voice` and the widget classes
`app.hearth.widget.NewChatWidget` and `VoiceWidget` are known to launchers outside the app, so they stay
put even when code around them moves. So do `app.hearth.action.OPEN_CHAT`, its extra
`app.hearth.extra.CONVERSATION_ID` and the notification channels `replies` and `tasks`: a notification posted by one version
of the app may be tapped after the next is installed.

**The picture server shares one graphics card with the chat server.** `ImageInteractor` therefore asks the chat
server to unload its models before every picture and the picture server to free its memory after it, also when
the picture fails or is given up on. Keep both when changing it.

**A picture job the server has forgotten is given up on.** A picture server that restarted holds the job nowhere:
not in its history, not running, not waiting. `ImageService` allows three looks in a row that read the queue and
find the job in none of them, for the moment between finishing and being written into the history, and then fails
with no picture, well before either wait runs out. A queue that cannot be read counts for nothing either way.
