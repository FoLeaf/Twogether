package app.couplespace.twogether

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.core.view.WindowCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class MainActivity : ComponentActivity() {
    private val navigation = MutableStateFlow<NavigationRequest?>(null)
    private val resumed = MutableStateFlow(false)
    private val app get() = application as CoupleApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        handle(intent)
        setContent {
            val data by app.repository.state.collectAsStateWithLifecycle()
            val target by navigation.collectAsStateWithLifecycle()
            val visible by resumed.collectAsStateWithLifecycle()
            val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { startListening(data) }
            var asked by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(data.session?.id, data.session?.readyForSpace, data.chatNotifications, data.dateNotifications, visible) {
                val active = data.session?.readyForSpace == true && data.session?.space?.isNotBlank() == true
                Notices.backgroundWork(this@MainActivity, active &&
                    (data.chatNotifications || data.dateNotifications || DateWidgets.installed(this@MainActivity)))
                if (visible && active && (data.chatNotifications || data.dateNotifications) && !asked &&
                    Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) {
                    asked = true
                    permissions.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else if (visible || !active || !data.chatNotifications) startListening(data)
            }
            CoupleTheme {
                val light = !LocalNight.current
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = light
                        isAppearanceLightNavigationBars = light
                    }
                }
                Surface(color = Linen, modifier = Modifier.fillMaxSize()) {
                    OtaHost(app.repository.updates, visible) {
                        MainContent(app.repository, data, app.location, target, visible)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        val target = when (intent.action) {
            Notices.OPEN_CHAT, Notices.OPEN_SHARE -> Tab.CHAT
            DateWidgets.OPEN_HOME, DesktopPhotos.OPEN_WIDGETS, PeriodReminders.OPEN_PERIOD -> Tab.HOME
            else -> return
        }
        val shareId = if (intent.action == Notices.OPEN_SHARE) {
            intent.data?.lastPathSegment?.takeIf { it.matches(Regex("[a-z0-9]{15}")) } ?: return
        } else null
        navigation.value = NavigationRequest(target, (navigation.value?.sequence ?: 0) + 1, shareId,
            intent.action == PeriodReminders.OPEN_PERIOD, intent.action == DesktopPhotos.OPEN_WIDGETS,
            intent.data?.takeIf { intent.action == DesktopPhotos.OPEN_WIDGETS && it.scheme == "garden" && it.isHierarchical })
        intent.action = null
        if (shareId != null) Notices.clearShare(this, shareId)
        else if (target == Tab.CHAT) Notices.clearMessage(this)
    }

    override fun onResume() {
        super.onResume()
        resumed.value = true
        app.repository.updates.foreground(true)
        app.foreground(true)
        DateWidgets.refresh(this)
        PeriodReminders.refresh(this, deliver = false)
    }

    override fun onPause() {
        resumed.value = false
        app.repository.updates.foreground(false)
        app.repository.chatVisible = false
        app.foreground(false)
        super.onPause()
    }

    private fun startListening(data: ScreenData) {
        val service = Intent(this, MessageService::class.java)
        if (data.session?.readyForSpace == true && data.chatNotifications &&
            NotificationManagerCompat.from(this).areNotificationsEnabled() && resumed.value) {
            if (!app.serviceRunning) {
                try { ContextCompat.startForegroundService(this, service) } catch (_: IllegalStateException) { }
            }
        } else if (data.session?.readyForSpace != true || !data.chatNotifications) stopService(service)
    }
}

private enum class Tab(val label: String, val outlineIcon: ImageVector, val filledIcon: ImageVector) {
    HOME("我们", CoupleIcon, FilledCoupleIcon),
    CHAT("聊天", ChatIcon, FilledChatIcon),
    RECORDS("记录", CalendarIcon, FilledCalendarIcon),
}

private val PrimaryNavigationHeight = 78.dp

private data class NavigationRequest(
    val tab: Tab, val sequence: Int, val shareId: String?, val period: Boolean, val widgets: Boolean, val widgetLink: android.net.Uri?,
)

@Composable
private fun MainContent(repo: CoupleRepository, data: ScreenData, location: LiveLocation, target: NavigationRequest?, resumed: Boolean) {
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var seenTarget by remember { mutableIntStateOf(0) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var widgetsOpen by rememberSaveable { mutableStateOf(false) }
    var widgetRoute by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    var locationOpen by rememberSaveable { mutableStateOf(false) }
    var checklistOpen by rememberSaveable { mutableStateOf(false) }
    var periodOpen by rememberSaveable { mutableStateOf(false) }
    var periodCardTarget by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var usageOpen by rememberSaveable { mutableStateOf(false) }
    var questionsOpen by rememberSaveable { mutableStateOf(false) }
    var chatTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val screens = rememberSaveableStateHolder()
    val session = data.session
    val gender = session?.gender
    var hugMoment by remember(session?.id) { mutableStateOf<String?>(null) }
    var moodReply by remember(session?.id) { mutableStateOf<String?>(null) }
    val activeSession = session?.takeIf { it.readyForSpace }
    PairingObserver(repo, session, resumed)
    val moodDay by produceState(beijingToday(), activeSession?.id, resumed) {
        while (activeSession != null && resumed) {
            value = beijingToday()
            val now = java.time.OffsetDateTime.now(beijingOffset)
            val midnight = now.toLocalDate().plusDays(1).atStartOfDay().atOffset(beijingOffset)
            delay(java.time.Duration.between(now, midnight).toMillis().coerceIn(1, 30_000))
        }
    }
    LaunchedEffect(moodDay, activeSession?.id) { if (activeSession != null) repo.expireMoods() }
    LaunchedEffect(target, activeSession?.id) {
        if (target != null && target.sequence > seenTarget && activeSession != null) {
            seenTarget = target.sequence
            settings = false
            val link = target.widgetLink?.takeIf { it.getQueryParameter("owner") == activeSession.id }
            widgetRoute = link
            widgetsOpen = target.widgets && (link == null || link.host == "manage")
            locationOpen = false
            checklistOpen = false
            periodOpen = target.period
            periodCardTarget = null
            usageOpen = false
            questionsOpen = false
            val share = link?.takeIf { it.host == "share" }?.getQueryParameter("value")
                ?.takeIf { id -> data.items("messages").any { it.id == id && !it.optBoolean("recalled") } }
            tab = if (share != null) Tab.CHAT else target.tab
            chatTarget = share ?: if (target.tab == Tab.CHAT) target.shareId ?: OpenLatestChat else null
        }
    }
    val locationState by location.state.collectAsStateWithLifecycle()
    val showingChat = data.ready && activeSession != null && tab == Tab.CHAT && !settings && !widgetsOpen
    LaunchedEffect(showingChat) {
        if (!showingChat) hugMoment = null
    }
    val chatVisible = showingChat && !locationOpen && !periodOpen && resumed
    DisposableEffect(chatVisible) {
        repo.chatVisible = chatVisible
        onDispose { repo.chatVisible = false }
    }
    val density = LocalDensity.current
    var headerHeight by remember { mutableIntStateOf(0) }
    var settingsHeaderHeight by remember { mutableIntStateOf(0) }
    val topClearance = with(density) { headerHeight.toDp() }.coerceAtLeast(64.dp)
    val sheetClearance = if (settings) with(density) { settingsHeaderHeight.toDp() }.coerceAtLeast(64.dp) else topClearance
    CompositionLocalProvider(LocalSheetTitleClearance provides sheetClearance, LocalPortraits provides portraits(repo, data)) {
        val statusHeight = with(density) { systemInsets.getTop(this).toFloat() }
        val showGarden = activeSession != null && tab == Tab.RECORDS && !settings
        val sky = recordSky()
        Box(Modifier.fillMaxSize().drawBehind {
            if (showGarden) drawRect(sky, size = androidx.compose.ui.geometry.Size(size.width, statusHeight))
        }.windowInsetsPadding(systemInsets)) {
            when {
                !data.ready -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                session == null || session.mustChange -> AccountScreen(repo, session)
                gender == null -> GenderScreen(repo, back = { scope.launch { repo.logout() } })
                settings -> SettingsScreen(repo, data, location, locationState, resumed, onBack = { settings = false }, openWidgets = { widgetsOpen = true },
                    onHeaderHeight = { settingsHeaderHeight = it }, onLogout = {
                    Tab.entries.forEach { screens.removeState("${session.id}-${it.name}") }
                    settings = false
                    locationOpen = false
                    checklistOpen = false
                    periodOpen = false
                    periodCardTarget = null
                    usageOpen = false
                    questionsOpen = false
                    chatTarget = null
                    tab = Tab.HOME
                })
                session.space.isBlank() -> UnpairedHome(repo, data, resumed) { settings = true }
                else -> {
                    val recordsVisible = tab == Tab.RECORDS
                    val showTabs = WindowInsets.ime.getBottom(density) == 0
                    val bottomClearance = if (showTabs) PrimaryNavigationHeight else 0.dp
                    val glassEnabled = Build.VERSION.SDK_INT >= 33 && data.glass
                    Box(Modifier.fillMaxSize().background(Linen).gardenEntry(Unit, -1, 32, 280)) {
                        // A bounded, session-scoped cache: only the last visible lazy viewport
                        // survives a tab switch. Hidden records have no placement or input.
                        key(session.id, session.space) {
                            val progress = remember { Animatable(if (recordsVisible) 1f else 0f) }
                            var visited by remember { mutableStateOf(false) }
                            LaunchedEffect(recordsVisible) {
                                if (recordsVisible) visited = true
                                progress.animateTo(if (recordsVisible) 1f else 0f, tween(if (recordsVisible) 205 else 145))
                            }
                            if (recordsVisible || visited) {
                                val content = remember(data.session, data.connected, data.mediaVersion, data.glass,
                                    data.items("album"), data.items("photo_books"), data.items("dates"), data.items("journals")) {
                                    data.copy(records = data.records.filterKeys { kind -> kind in RecordTab.entries.map { it.collection } },
                                        pending = emptyList())
                                }
                                Box(Modifier.matchParentSize().layout { measurable, constraints ->
                                    val child = measurable.measure(constraints)
                                    layout(child.width, child.height) {
                                        if (progress.value > 0f) child.placeWithLayer(0,0) {
                                            alpha = progress.value
                                            translationX = 22.dp.toPx() * (1f - alpha)
                                        }
                                    }
                                }) {
                                    screens.SaveableStateProvider("${session.id}-${Tab.RECORDS.name}") {
                                        CompositionLocalProvider(LocalTopClearance provides 0.dp,
                                            LocalBottomClearance provides PrimaryNavigationHeight) {
                                            RecordsScreen(repo, content, recordsVisible)
                                        }
                                    }
                                }
                            }
                        }
                        AnimatedContent(targetState = tab, modifier = Modifier.matchParentSize(), label = "Main page",
                            transitionSpec = {
                                val dx = with(density) { 22.dp.roundToPx() } * pageDirection(initialState.ordinal, targetState.ordinal)
                                (slideInHorizontally(tween(230)) { dx } + fadeIn(tween(200))) togetherWith
                                    (slideOutHorizontally(tween(165)) { -dx / 2 } + fadeOut(tween(145)))
                            }) { page ->
                            if (page != Tab.RECORDS) screens.SaveableStateProvider("${session.id}-${page.name}") {
                                CompositionLocalProvider(
                                    LocalTopClearance provides topClearance,
                                    LocalBottomClearance provides bottomClearance,
                                ) {
                                    val openShare: (String) -> Unit = { id ->
                                        chatTarget = id
                                        tab = Tab.CHAT
                                    }
                                    when (page) {
                                        Tab.HOME -> TogetherScreen(repo, data, moodDay, openShare, openPeriod = { periodOpen = true },
                                            openUsage = { usageOpen = true }, openQuestions = { questionsOpen = true },
                                            location = location, locationState = locationState,
                                            openMap = { locationOpen = true }, resumed = resumed && tab == page,
                                            openChecklist = { checklistOpen = true },
                                            writeReply = { text ->
                                                chatTarget = OpenLatestChat
                                                moodReply = text
                                                tab = Tab.CHAT
                                            })
                                        Tab.CHAT -> ChatScreen(repo, location, data, chatVisible, glassEnabled, chatTarget,
                                            moodReply = moodReply, consumeReply = { moodReply = null },
                                            onHug = { hugMoment = it },
                                            openPeriod = { id, kind, day ->
                                                periodCardTarget = arrayListOf(id, kind, day.orEmpty())
                                                periodOpen = true
                                            }) { chatTarget = null }
                                        Tab.RECORDS -> Unit
                                    }
                                }
                            }
                        }
                        if (!recordsVisible) {
                            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(topClearance + 12.dp)
                                .background(Brush.verticalGradient(0f to Linen, 0.72f to Linen, 1f to Color.Transparent)))
                        }
                        if (!recordsVisible) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().onSizeChanged { headerHeight = it.height }
                            .background(Linen)) {
                            Header(if (tab == Tab.HOME) stringResource(R.string.app_name) else tab.label) {
                                when (tab) {
                                    Tab.CHAT -> {
                                        val connectionLabel = when (data.chatConnection) {
                                            ChatConnection.CONNECTING -> "连接中…"
                                            ChatConnection.OFFLINE -> "离线"
                                            ChatConnection.ONLINE -> null
                                        }
                                        if (connectionLabel != null) Text(connectionLabel,
                                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                            style = MaterialTheme.typography.bodySmall, color = Muted)
                                        val sharing = locationState.sharing || locationState.partner != null
                                        IconButton(onClick = { locationOpen = true }) {
                                            BadgedBox(badge = { if (sharing) Badge(containerColor = Rose) }) {
                                                Icon(Icons.Outlined.LocationOn, if (sharing) "位置共享中" else "位置",
                                                    tint = if (sharing) Rose else Ink)
                                            }
                                        }
                                    }
                                    Tab.HOME -> {
                                        val prefs = LocalGarden.current
                                        val night = LocalNight.current
                                        IconButton(onClick = { prefs.select(if (night) GardenMode.DAY else GardenMode.NIGHT) }) {
                                            SkyIcon(night)
                                        }
                                        IconButton(onClick = { settings = true }) { Icon(Icons.Outlined.Settings, "设置") }
                                    }
                                    Tab.RECORDS -> Unit
                                }
                            }
                        }
                        if (tab == Tab.CHAT && data.chatConnection == ChatConnection.ONLINE) {
                            hugMoment?.let { id ->
                                HugMoment(id, Modifier.align(Alignment.TopCenter).padding(top = 3.dp)) { hugMoment = null }
                            }
                        }
                        if (showTabs) {
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(PrimaryNavigationHeight)
                                .then(if (tab == Tab.CHAT) Modifier.background(Paper) else
                                    Modifier.background(Brush.verticalGradient(listOf(Color.Transparent, Linen, Linen)))))
                            PrimaryNavigation(tab, Modifier.align(Alignment.BottomCenter)) { item ->
                                if (tab != item) {
                                    chatTarget = null
                                    checklistOpen = false
                                }
                                tab = item
                            }
                        }
                    }
                }
            }
            if (activeSession != null) {
                widgetRoute?.takeIf { it.getQueryParameter("owner") == activeSession.id }?.let { link ->
                    val value = link.getQueryParameter("value").orEmpty()
                    val context = androidx.compose.ui.platform.LocalContext.current
                    when (link.host) {
                        "calendar" -> runCatching { java.time.LocalDate.parse(value) }.getOrNull()?.let { day ->
                            var selected by rememberSaveable(value) { mutableStateOf(day.toString()) }
                            SharedCalendarSheet(repo, data, java.time.LocalDate.now(), java.time.LocalDate.parse(selected),
                                { selected = it.toString() }, resumed) { widgetRoute = null }
                        }
                        "share" -> LaunchedEffect(link) {
                            Notices.clearShare(context, value)
                            widgetRoute = null
                        }
                        "write", "photo" -> key(link) {
                            ShareComposer(repo, close = { widgetRoute = null }, sent = { id ->
                                widgetRoute = null
                                chatTarget = id
                                tab = Tab.CHAT
                            }, desktop = true, reply = value, initialTarget = link.getQueryParameter("target") ?: "letter",
                                scheduled = {
                                    widgetRoute = null
                                    android.widget.Toast.makeText(context, "已设定投递时间", android.widget.Toast.LENGTH_SHORT).show()
                                })
                        }
                    }
                }
                if (widgetsOpen) {
                    WidgetsScreen(repo, data, close = { widgetsOpen = false }) { id ->
                        widgetsOpen = false
                        settings = false
                        chatTarget = id
                        tab = Tab.CHAT
                    }
                }
                if (locationOpen) LocationScreen(repo, data, location, locationState, resumed) { locationOpen = false }
                if (periodOpen) PeriodCalendarScreen(repo, activeSession, resumed, back = {
                    periodCardTarget = null
                    periodOpen = false
                }, target = periodCardTarget?.getOrNull(0), targetKind = periodCardTarget?.getOrNull(1),
                    targetDay = periodCardTarget?.getOrNull(2)?.takeIf(String::isNotBlank)) { id ->
                    periodCardTarget = null
                    periodOpen = false
                    chatTarget = id
                    tab = Tab.CHAT
                }
                if (usageOpen) UsageScreen(repo, activeSession.id, resumed) { usageOpen = false }
                if (questionsOpen) QuestionsScreen(repo, resumed) { questionsOpen = false }
                if (checklistOpen) PanelSheet("100 件小事", close = { checklistOpen = false }) {
                    ChecklistScreen(repo, data)
                }
            }
        }
    }
}

@Composable
private fun PrimaryNavigation(tab: Tab, modifier: Modifier, select: (Tab) -> Unit) {
    Surface(modifier.fillMaxWidth().height(PrimaryNavigationHeight).padding(horizontal = 16.dp, vertical = 9.dp),
        shape = CircleShape, shadowElevation = if (tab == Tab.CHAT) 0.dp else 3.dp, color = Paper) {
        Row(Modifier.fillMaxSize().padding(5.dp).selectableGroup()
            .selectionTrack(tab.ordinal, Tab.entries.size, Blush)) {
            Tab.entries.forEach { item ->
                val selected = tab == item
                Row(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .selectable(selected, role = Role.Tab, onClick = { select(item) }),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    val tint = if (selected) SelectedInk else Muted
                    Icon(if (selected) item.filledIcon else item.outlineIcon, null, Modifier.size(21.dp), tint = tint)
                    Text(item.label, color = tint, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}
