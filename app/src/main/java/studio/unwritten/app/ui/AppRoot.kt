package studio.unwritten.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import studio.unwritten.app.AppGraph
import studio.unwritten.app.R
import studio.unwritten.app.ui.screens.*
import studio.unwritten.app.ui.theme.*
import studio.unwritten.core.model.UserProfile

object Routes {
    const val HOME = "home"; const val PROJECTS = "projects"; const val CHARACTERS = "characters"; const val MORE = "more"
    const val NEW = "new?channel={channel}"; fun newVideo(channelId: String? = null) = if (channelId == null) "new" else "new?channel=$channelId"
    const val CHANNEL = "channel/{id}"; fun channel(id: String) = "channel/$id"
    const val WIZARD = "wizard"
    const val PROJECT = "project/{id}"; fun project(id: String) = "project/$id"
    const val CHARACTER = "character/{id}"; fun character(id: String) = "character/$id"
    const val MODEL3D = "model3d/{id}?draft={draft}"; fun model3d(id: String, draft: String? = null) = if (draft == null) "model3d/$id" else "model3d/$id?draft=$draft"
    const val VOICE = "voice"; const val VOICE_FOR = "voice/{channel}"; fun voice(channelId: String) = "voice/$channelId"
    const val VIDEOS = "videos"; const val SCRIPT = "script"; const val RESEARCH = "research"; const val VISUAL = "visual"
    const val MODELS = "models"; const val USAGE = "usage"; const val SETTINGS = "settings"; const val HELP = "help"
}

/**
 * The app opens straight into the YouTube channels: no profile picker and no PIN. One local owner profile is
 * created automatically and keeps recording usage for the statistics screen.
 */
@Composable
fun AppRoot(graph: AppGraph, onLanguageChanged: () -> Unit) {
    val activeId by graph.settings.activeUser.collectAsStateWithLifecycle()
    val users by graph.db.users().observe().collectAsStateWithLifecycle(null)
    val ownerName = stringResource(R.string.owner_profile_name)
    LaunchedEffect(users) {
        val list = users ?: return@LaunchedEffect
        val current = list.firstOrNull { it.id == activeId && it.active }
        if (current == null) {
            val owner = list.firstOrNull { it.active && it.role == studio.unwritten.core.model.Role.ADMIN.name }?.toModel() ?: graph.users.ensureAdmin(ownerName)
            graph.settings.setActiveUser(owner.id)
        }
    }
    val me = users?.firstOrNull { it.id == activeId && it.active }?.toModel()
    val channelsReady by graph.channels.ready.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { graph.channels.init() }
    var onboarding by remember { mutableStateOf(!graph.settings.onboardingDone) }
    if (me == null || !channelsReady) { Box(Modifier.fillMaxSize().background(Ink)) { CircularProgressIndicator(Modifier.align(Alignment.Center), color = Gold) }; return }
    val nav = rememberNavController()
    if (onboarding) {
        OnboardingScreen(onDone = { createChannel ->
            graph.settings.onboardingDone = true; onboarding = false
            if (createChannel) nav.navigate(Routes.WIZARD)
        })
        return
    }
    AppScaffold(graph, me, nav, onLanguageChanged, replayOnboarding = { onboarding = true })
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun AppScaffold(graph: AppGraph, me: UserProfile, nav: NavHostController, onLanguageChanged: () -> Unit, replayOnboarding: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { UiErrors.errors.collect { e -> snackbar.showSnackbar("⚠ " + userMessage(ctx, e), withDismissAction = true, duration = SnackbarDuration.Long) } }
    // Test tags are exposed as resource ids (accessibility-based UI tests) for the whole screen, top bar included.
    Scaffold(Modifier.semantics { testTagsAsResourceId = true }, containerColor = Ink,
        snackbarHost = { SnackbarHost(snackbar) { d -> Snackbar(d, containerColor = Charcoal, contentColor = Danger, dismissActionContentColor = Gold) } },
        topBar = { ActiveChannelBar(graph, onOpen = { id -> nav.navigate(Routes.channel(id)) { launchSingleTop = true } }, onManage = { nav.navigate(Routes.HOME) { launchSingleTop = true; popUpTo(Routes.HOME) } }) },
        bottomBar = { BottomBar(nav) }) { pad ->
        // Test tags are exposed as resource ids for accessibility-based UI testing tools.
        Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize().background(Ink).semantics { testTagsAsResourceId = true }) {
            NavHost(nav, startDestination = Routes.HOME) {
                composable(Routes.HOME) {
                    ChannelsHomeScreen(graph, me, openChannel = { nav.navigate(Routes.channel(it)) }, createChannel = { nav.navigate(Routes.WIZARD) },
                        newVideo = { nav.navigate(Routes.newVideo(it)) }, openProject = { nav.navigate(Routes.project(it)) })
                }
                composable(Routes.WIZARD) { ChannelWizardScreen(graph, done = { id -> nav.popBackStack(); if (id != null) nav.navigate(Routes.channel(id)) }, openCharacter = { nav.navigate(Routes.character(it)) }) }
                composable(Routes.CHANNEL) { e ->
                    ChannelWorkspaceScreen(graph, me, e.arguments?.getString("id") ?: "", back = { nav.popBackStack() },
                        newVideo = { nav.navigate(Routes.newVideo(it)) }, openProject = { nav.navigate(Routes.project(it)) },
                        openVoice = { nav.navigate(Routes.voice(it)) }, openCharacter = { nav.navigate(Routes.character(it)) }, openCharacters = { nav.navigate(Routes.CHARACTERS) })
                }
                composable(Routes.NEW, arguments = listOf(navArgument("channel") { type = NavType.StringType; nullable = true; defaultValue = null })) { e ->
                    NewVideoScreen(graph, me, e.arguments?.getString("channel"), openVoiceSettings = { nav.navigate(Routes.voice(it)) },
                        openChannels = { nav.navigate(Routes.WIZARD) }, openCharacter = { nav.navigate(Routes.character(it)) }) { id -> nav.navigate(Routes.project(id)) }
                }
                composable(Routes.PROJECTS) { ProjectsScreen(graph, me) { nav.navigate(Routes.project(it)) } }
                composable(Routes.PROJECT) { e -> ProjectDetailScreen(graph, me, e.arguments?.getString("id") ?: "") { nav.popBackStack() } }
                composable(Routes.CHARACTERS) { CharacterLibraryScreen(graph, open = { nav.navigate(Routes.character(it)) }) }
                composable(Routes.CHARACTER) { e ->
                    CharacterStudioScreen(graph, e.arguments?.getString("id") ?: "", back = { nav.popBackStack() }, open3d = { cid, draft -> nav.navigate(Routes.model3d(cid, draft)) })
                }
                composable(Routes.MODEL3D, arguments = listOf(navArgument("draft") { type = NavType.StringType; nullable = true; defaultValue = null })) { e ->
                    ModelViewerScreen(graph, e.arguments?.getString("id") ?: "", e.arguments?.getString("draft"), back = { nav.popBackStack() })
                }
                composable(Routes.MORE) { MoreScreen(nav) }
                composable(Routes.VIDEOS) { VideoLibraryScreen(graph, me) }
                composable(Routes.SCRIPT) { ScriptStudioScreen(graph, me) }
                composable(Routes.RESEARCH) { ResearchStudioScreen(graph, me) }
                composable(Routes.VOICE) { VoiceSettingsScreen(graph, null, openModels = { nav.navigate(Routes.MODELS) }, openChannels = { nav.navigate(Routes.WIZARD) }) }
                composable(Routes.VOICE_FOR) { e -> VoiceSettingsScreen(graph, e.arguments?.getString("channel"), openModels = { nav.navigate(Routes.MODELS) }, openChannels = { nav.navigate(Routes.WIZARD) }) }
                composable(Routes.VISUAL) { VisualStudioScreen(graph, me) }
                composable(Routes.MODELS) { ModelManagerScreen(graph, me) }
                composable(Routes.USAGE) { UsageScreen(graph, me) }
                composable(Routes.SETTINGS) { AppSettingsScreen(graph, onLanguageChanged = onLanguageChanged, replayOnboarding = replayOnboarding) }
            }
        }
    }
}

@Composable
private fun BottomBar(nav: NavHostController) {
    val current = nav.currentBackStackEntryAsState().value?.destination?.route
    val items = listOf(
        Triple(Routes.HOME, R.string.nav_channels, Icons.Filled.Tv),
        Triple(Routes.NEW, R.string.nav_new, Icons.Filled.AddCircle),
        Triple(Routes.PROJECTS, R.string.nav_projects, Icons.Filled.Folder),
        Triple(Routes.CHARACTERS, R.string.nav_characters, Icons.Filled.Face),
        Triple(Routes.MORE, R.string.nav_more, Icons.Filled.Menu),
    )
    NavigationBar(containerColor = Charcoal) {
        items.forEach { (route, label, icon) ->
            val target = if (route == Routes.NEW) Routes.newVideo() else route
            NavigationBarItem(selected = current == route, onClick = { if (current != route) nav.navigate(target) { launchSingleTop = true; popUpTo(Routes.HOME) } },
                icon = { Icon(icon, stringResource(label)) }, label = { Text(stringResource(label), style = MaterialTheme.typography.labelSmall, maxLines = 1) }, alwaysShowLabel = true,
                colors = NavigationBarItemDefaults.colors(selectedIconColor = OnAccent, indicatorColor = Gold, unselectedIconColor = Muted, selectedTextColor = Gold, unselectedTextColor = Muted))
        }
    }
}

@Composable
fun MoreScreen(nav: NavHostController) {
    val groups: List<Pair<Int, List<Triple<String, Int, ImageVector>>>> = listOf(
        R.string.more_production to listOf(
            Triple(Routes.VOICE, R.string.nav_voice, Icons.Filled.RecordVoiceOver),
            Triple(Routes.MODELS, R.string.nav_models, Icons.Filled.Memory),
            Triple(Routes.VIDEOS, R.string.nav_videos, Icons.Filled.VideoLibrary),
        ),
        R.string.more_studios to listOf(
            Triple(Routes.SCRIPT, R.string.nav_script, Icons.Filled.Description),
            Triple(Routes.RESEARCH, R.string.nav_research, Icons.Filled.Search),
            Triple(Routes.VISUAL, R.string.nav_visual, Icons.Filled.Movie),
        ),
        R.string.more_app to listOf(
            Triple(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings),
            Triple(Routes.USAGE, R.string.nav_usage, Icons.Filled.BarChart),
        ),
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        ScreenTitle(stringResource(R.string.nav_more))
        groups.forEach { (title, entries) ->
            Text(stringResource(title).uppercase(), style = MaterialTheme.typography.labelSmall, color = Gold, modifier = Modifier.padding(top = Space.m))
            entries.forEach { (route, label, icon) -> SettingsRow(icon, stringResource(label)) { nav.navigate(route) } }
        }
    }
}

/** Short first-run introduction; can be skipped and replayed from Settings. */
@Composable
fun OnboardingScreen(onDone: (createChannel: Boolean) -> Unit) {
    val pages = listOf(
        Triple(Icons.Filled.Tv, R.string.onb1_title, R.string.onb1_text),
        Triple(Icons.Filled.Face, R.string.onb2_title, R.string.onb2_text),
        Triple(Icons.Filled.RecordVoiceOver, R.string.onb3_title, R.string.onb3_text),
        Triple(Icons.Filled.Movie, R.string.onb4_title, R.string.onb4_text),
    )
    var page by remember { mutableStateOf(0) }
    val (icon, title, text) = pages[page]
    Column(Modifier.fillMaxSize().background(Ink).systemBarsPadding().padding(Space.xl), verticalArrangement = Arrangement.SpaceBetween) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("UNWRITTEN", style = MaterialTheme.typography.titleLarge, color = Gold)
            TextButton({ onDone(false) }) { Text(stringResource(R.string.skip), color = Muted) }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.l)) {
            Icon(icon, null, tint = Gold, modifier = Modifier.size(72.dp))
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, color = Ivory)
            Text(stringResource(text), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = Muted)
        }
        Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                pages.indices.forEach { i -> Box(Modifier.padding(4.dp).size(if (i == page) 10.dp else 8.dp).background(if (i == page) Gold else Outline, androidx.compose.foundation.shape.CircleShape)) }
            }
            Text(stringResource(R.string.onb_step, page + 1, pages.size), color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterHorizontally))
            if (page < pages.lastIndex) GoldButton(stringResource(R.string.next), Modifier.fillMaxWidth()) { page++ }
            else {
                GoldButton(stringResource(R.string.create_first_channel), Modifier.fillMaxWidth()) { onDone(true) }
                QuietButton(stringResource(R.string.explore_first), Modifier.fillMaxWidth()) { onDone(false) }
            }
            if (page > 0) TextButton({ page-- }, Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.back), color = Muted) }
        }
    }
}
