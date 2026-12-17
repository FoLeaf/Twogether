package app.couplespace.twogether

import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth

@Composable
internal fun PeriodCalendarScreen(repo: CoupleRepository, session: Session, resumed: Boolean, back: () -> Unit,
                                  target: String? = null, targetKind: String? = null, targetDay: String? = null,
                                  cardSent: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val online = periodOnline()
    val date by produceState(beijingToday(), resumed) {
        while (resumed) {
            value = beijingToday()
            delay(30_000)
        }
    }
    val today = LocalDate.parse(date)
    val complete = session.gender == Gender.FEMALE
    var snapshot by remember { mutableStateOf<JSONObject?>(null) }
    var activity by remember { mutableStateOf<JSONObject?>(null) }
    var entryActivity by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var page by rememberSaveable { mutableStateOf("") }
    var overlay by rememberSaveable(target) { mutableStateOf(if (targetKind in periodReviewKinds && target != null) "review:$target" else "") }
    var selectedDay by rememberSaveable(targetDay) { mutableStateOf(targetDay ?: date) }
    var preferredDay by rememberSaveable(targetDay) { mutableIntStateOf(LocalDate.parse(selectedDay).dayOfMonth) }
    var monthText by rememberSaveable(targetDay) { mutableStateOf(YearMonth.from(LocalDate.parse(selectedDay)).toString()) }
    var draftId by rememberSaveable { mutableStateOf(newId()) }
    var entryStart by rememberSaveable { mutableStateOf<String?>(null) }
    var sendingId by rememberSaveable { mutableStateOf(newId()) }
    var sendingPayload by rememberSaveable { mutableStateOf("") }
    var inboxHandled by rememberSaveable { mutableStateOf(target != null) }
    var openedInvite by rememberSaveable(target) { mutableStateOf(false) }
    var triedPrompt by rememberSaveable(date, complete) { mutableStateOf(false) }
    var revokePending by remember { mutableStateOf(repo.isPeriodSharingRevokePending()) }
    var calendarPending by remember { mutableStateOf(repo.isCalendarRevokePending(session.id)) }

    val profile = snapshot?.optJSONObject("profile")
    val enabled = profile != null && !profile.optBoolean("disabled")
    val entries = remember(snapshot) { snapshot?.periodEntries().orEmpty() }
    val notes = remember(snapshot) { snapshot?.optJSONArray("notes")?.objects().orEmpty().associateBy { it.getString("day") } }
    val intimacy = remember(snapshot) { snapshot?.optJSONArray("intimacy")?.objects().orEmpty() }
    val intimacyByDay = remember(intimacy) { intimacy.groupBy { it.getString("day") } }
    val intimateDays = if (profile?.optBoolean("showIntimacy") == true) intimacyByDay.keys else emptySet()
    val projection = remember(snapshot, today) {
        if (enabled) projectPeriod(entries, today, profile?.optInt("cycle", 28) ?: 28) else null
    }
    val forecast = projection?.forecast
    val next = forecast?.start
    val duration = profile?.optInt("duration", 5) ?: 5
    val active = snapshot?.optBoolean("active") == true
    val latest = entries.firstOrNull()
    val month = YearMonth.parse(monthText)
    val selected = LocalDate.parse(selectedDay)
    val ringMonth = YearMonth.from(selected)
    val actualDays = remember(ringMonth, entries) { recordedDays(ringMonth, entries) }
    val pendingDays = latest?.takeIf { active && it.start < today }?.let { it.start.plusDays(1)..today }
    val dayMark = calendarMark(selected, actualDays, pendingDays, forecast)
    val period = remember(selected, today, entries, active) {
        entries.firstOrNull { selected in it.start..it.through(today, active && it == latest) }
    }
    val sharing = enabled && profile?.optBoolean("sharing") == true && !revokePending
    val partner = activity?.optJSONObject("partner").takeIf { resumed && online }
    val hasPartner = activity?.optBoolean("hasPartner") == true && online && resumed
    val inbox = remember(activity) { activity?.optJSONArray("inbox")?.objects().orEmpty() }
    var reminderNotificationsEnabled by remember(context) { mutableStateOf(PeriodReminders.canNotify(context)) }
    val reminderPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        reminderNotificationsEnabled = PeriodReminders.canNotify(context)
        PeriodReminders.refresh(context, deliver = false)
    }

    fun openReminderNotificationSettings() = context.startActivity(PeriodReminders.notificationSettingsIntent(context))

    fun notify(text: String) { scope.launch { snackbar.showSnackbar(text) } }
    fun display(name: String) { error = null; overlay = name }
    fun closeOverlay() { if (!busy) display("") }
    fun load(value: JSONObject) { activity = value; snapshot = value }
    fun task(fallback: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                error = periodAttempt(fallback, action)
            } finally {
                revokePending = repo.isPeriodSharingRevokePending()
                busy = false
            }
        }
    }
    fun refresh(fromEntry: Boolean = false) = task("经期日历加载失败，请重试") {
        try {
            val loaded = repo.calendar()
            load(loaded)
            if (fromEntry) entryActivity = loaded
        } catch (failure: IOException) {
            activity = null
            throw failure
        }
    }
    LaunchedEffect(calendarPending, online, resumed) {
        while (calendarPending && online && resumed) {
            try {
                repo.finishCalendarRevoke(session.id)
                load(repo.calendar())
                calendarPending = false
            } catch (_: IOException) {
                delay(2_000)
            }
        }
    }
    fun change(path: String, payload: JSONObject? = null, method: String = "PUT",
               done: () -> Unit = { display("") }) = task("经期日历未能更新，请重试") {
        load(repo.calendar(method, path, payload))
        done()
    }
    fun send(kind: String, body: JSONObject = json(), openChat: Boolean = true) {
        body.put("kind", kind)
        val payload = body.toString()
        if (sendingPayload != payload) {
            sendingPayload = payload
            sendingId = newId()
        }
        task("聊天卡片未能发送，请重试") {
            val id = sendingId
            repo.periodCard(id, "POST", body)
            sendingPayload = ""
            display("")
            if (openChat) cardSent(id)
            else notify("已发送")
        }
    }
    fun select(day: LocalDate, center: Boolean = true) {
        selectedDay = day.toString()
        if (center) preferredDay = day.dayOfMonth
        monthText = YearMonth.from(day).toString()
        error = null
    }
    fun editEntry(id: String? = null, start: LocalDate? = null, correction: Boolean = false) {
        draftId = id ?: newId()
        entryStart = start?.toString()
        display(if (correction) "correct:$draftId" else "entry:$draftId")
    }
    fun advancePeriod() {
        val entry = latest ?: return
        change("/entry/${entry.id}", json("start" to selectedDay, "end" to entry.end?.toString().orEmpty())) {
            display("")
            notify("已提前本次经期")
        }
    }

    LaunchedEffect(resumed) {
        if (resumed) reminderNotificationsEnabled = PeriodReminders.canNotify(context)
    }
    LaunchedEffect(resumed, online, date) {
        if (resumed && online) refresh(fromEntry = true)
        if (!resumed || !online) entryActivity = null
        if (!online) activity = null
    }
    LaunchedEffect(snapshot, target, targetKind, resumed, online) {
        if (snapshot == null || target == null || targetKind != "invite" || openedInvite || !resumed || !online) return@LaunchedEffect
        val failure = periodAttempt("邀请未能打开，请重试") {
            val invitation = repo.periodCard(target, "GET")
            openedInvite = true
            if (complete && profile == null && invitation.optString("kind") == "invite" && invitation.optBoolean("actionable")) {
                draftId = newId()
                entryStart = null
                monthText = YearMonth.from(today.minusMonths(1)).toString()
                display("past")
            }
        }
        if (failure != null) notify(failure)
    }
    LaunchedEffect(resumed, online, busy) {
        while (resumed && online && !busy) {
            delay(8_000)
            val failure = attempt("经期状态加载失败") { activity = repo.periodActivity() }
            if (failure != null) activity = null
        }
    }
    LaunchedEffect(snapshot, page, overlay, busy, resumed, online) {
        if (!inboxHandled && snapshot != null && page.isEmpty() && overlay.isEmpty() && !busy && resumed && online) {
            inboxHandled = true
            inbox.firstOrNull { complete || it.optString("kind") != "request" }?.let { display("review:${it.id}") }
        }
    }
    val promptKey = if (complete) "performancePrompt" else "partnerPerformancePrompt"
    val canPrompt = entryActivity?.optBoolean(promptKey) == true && activity?.optBoolean(promptKey) == true
    LaunchedEffect(canPrompt, complete, page, overlay, busy, resumed, online, selectedDay, date) {
        if (canPrompt && !triedPrompt && page.isEmpty() && overlay.isEmpty() && inbox.isEmpty() && !busy && resumed && online &&
            (!complete || selectedDay == date)) {
            triedPrompt = true
            task("表现提醒加载失败") {
                val claimed = repo.periodActivity("POST", "/prompt", json("partner" to !complete)).optBoolean("claimed")
                if (claimed) display(if (complete) "field:performance" else "selfRating")
                activity = repo.periodActivity()
            }
        }
    }

    val partnerEndedToday = partner?.optBoolean("endedToday") == true
    val partnerRecordedToday = partner?.optBoolean("active") == true || partnerEndedToday
    val canCare = partner != null && canOfferCare(partnerRecordedToday, partner.periodDate("next"), today)
    val canRequest = sharing && canOfferCare(active || latest?.end == today, next, today)
    val action = when {
        selected > today -> null
        active && period != null && period == latest -> "end"
        period?.end == selected -> "correct"
        period != null && period.end == null -> "fillEnd"
        period != null -> null
        selected == today && !active -> "start"
        else -> "history"
    }
    val note = notes[selectedDay]
    val dailyIntimacy = intimacyByDay[selectedDay].orEmpty()
    val mayAdvance = latest != null && period == null && selected < latest.start &&
        selected >= latest.start.minusDays(duration.toLong())
    val requestId = if (!complete && partner != null) inbox.firstOrNull { it.optString("kind") == "request" }?.id else null
    val mail = periodMail(repo, session, complete, resumed && online && activity != null &&
        (if (complete) sharing else partner != null), requestId)
    var preset by rememberSaveable { mutableStateOf("") }
    fun composeCare(text: String = "", reply: String = "") {
        preset = text
        display("care:$reply")
    }
    fun openMonth() {
        monthText = YearMonth.from(selected).toString()
        display("month")
    }
    fun openDates(kind: String, day: LocalDate? = null) {
        entryStart = day?.toString()
        monthText = YearMonth.from(day ?: (latest?.start ?: today).minusMonths(1)).toString()
        draftId = newId()
        display(kind)
    }
    fun cycleAction() {
        when (action) {
            "history" -> openDates("past", selected)
            "correct", "fillEnd" -> editEntry(id = period?.id, correction = true)
            "start", "end" -> openDates(action, selected)
        }
    }
    val ready = complete && snapshot != null && (enabled || profile == null)
    val topTint = if (complete) lerp(Color(0xFFDFF3ED), Color(0xFF2D2C52), LocalDusk.current) else gardenSky(true, LocalDusk.current)
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back, enabled = !busy) { Icon(Icons.Filled.KeyboardArrowDown, "收起") }
            Text(if (complete) "经期助手" else "伴侣关怀", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (ready) IconButton(onClick = ::openMonth, enabled = !busy) {
                Icon(CalendarIcon, "经期日历")
            }
            if (complete && profile != null) IconButton(onClick = { error = null; page = "settings" }, enabled = !busy) {
                Icon(Icons.Filled.Settings, "经期设置")
            }
        }
    }
    FullPage(close = { if (!busy) back() }) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            key(complete) {
                val scroll = rememberLazyListState()
                val gardenVisible by remember { derivedStateOf { scroll.firstVisibleItemIndex == 0 } }
                val margin = Modifier.fillMaxWidth().windowInsetsPadding(systemInsets.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = PageMargin)
                val top = topTint
                LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight()
                    .background(if (gardenVisible) top else Linen)
                    .windowInsetsPadding(systemInsets.only(WindowInsetsSides.Top))
                    .background(Brush.verticalGradient(listOf(if (complete && gardenVisible) top else Linen, Linen))),
                    state = scroll, contentPadding = PaddingValues(bottom = systemInsets.asPaddingValues().calculateBottomPadding() + 20.dp)) {
                    item {
                        if (complete) {
                            Box(Modifier.windowInsetsPadding(systemInsets.only(WindowInsetsSides.Horizontal))) { header() }
                            if (ready) {
                                Box(Modifier.fillMaxWidth().windowInsetsPadding(systemInsets.only(WindowInsetsSides.Horizontal))
                                    .padding(horizontal = 8.dp)) {
                                    PetalMonth(today, selected, period, actualDays, pendingDays, forecast, notes.keys, intimateDays,
                                        resumed && gardenVisible && page.isEmpty() && overlay.isEmpty(), !busy,
                                        move = { delta -> if (!busy) select(ringMonth.plusMonths(delta.toLong()).preferredDay(preferredDay), false) },
                                        select = { if (!busy) select(it) }, calendar = ::openMonth)
                                }
                                Column(margin) {
                                    projection?.let { model ->
                                        PredictionPanel(model, dayMark, today, busy, { select(it) }, { display("forecast") })
                                    }
                                    PeriodDateNav(selected, today, busy, ::openMonth) { select(it) }
                                }
                            }
                        } else CareGardenHeader(resumed && gardenVisible && page.isEmpty() && overlay.isEmpty(), today, partner, header)
                    }
                    if (overlay.isEmpty() && page.isEmpty()) error?.let { text -> item { Text(text, margin, color = Terracotta) } }
                    if (revokePending && complete) item { Text("已停止分享 · 等待联网同步", margin, color = Muted) }
                    items(inbox, key = { it.id }) { card ->
                        if (card.id != requestId || mail.letter?.waiting != true) Box(margin) {
                            DetailButton(periodCardTitle(card.optString("kind")), "待处理", ChatIcon, !busy) { display("review:${card.id}") }
                        }
                    }
                    when {
                        snapshot == null || (!complete && activity == null) -> item {
                            Column(margin, horizontalAlignment = Alignment.CenterHorizontally) {
                                if (busy) CircularProgressIndicator()
                                else {
                                    Text("暂时无法加载", color = Muted)
                                    SecondaryButton(onClick = { refresh(fromEntry = true) }) { Text("重试") }
                                    if (complete && !revokePending && repo.wasPeriodSharingEnabled()) {
                                        TextButton(onClick = { repo.revokePeriodSharing(); revokePending = true; refresh() }) { Text("停止共享") }
                                    }
                                }
                            }
                        }
                        !complete -> item {
                            Column(margin.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (partner == null) {
                                    Text("伴侣暂未共享经期", style = MaterialTheme.typography.titleMedium)
                                    if (hasPartner && activity?.optBoolean("canInvite") == true) PrimaryButton(onClick = { display("invite") }, enabled = !busy) { Text("邀请启用") }
                                } else {
                                    val letter = mail.letter
                                    PeriodLetterCard(letter, busy,
                                        open = { if (letter?.waiting == true) display("review:$it") else cardSent(it) },
                                        reply = if (canCare) ({ composeCare(reply = it) }) else null,
                                        accept = if (letter?.waiting == true) ({
                                            task("未能接受心愿，请重试") {
                                                val result = repo.periodCard(letter.id, "PUT", json("accept" to true))
                                                activity = repo.periodActivity()
                                                notify(if (result.optString("state") == "accepted") "已答应" else "心愿已处理或失效")
                                            }
                                        }) else null)
                                    if (canCare) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("送去关心", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                            TextButton(onClick = { composeCare() }, enabled = !busy) {
                                                Icon(Icons.Filled.Edit, null, Modifier.size(18.dp))
                                                Text(" 写一句")
                                            }
                                        }
                                        CareButtons(false, !busy, "") { composeCare(it) }
                                    }
                                    mail.record?.let { SharedDayCard(it, cardSent) }
                                    ToolCard {
                                        DetailButton("建议代填", "", CalendarIcon, !busy) { entryStart = null; display("proposal") }
                                        if (partnerRecordedToday) {
                                            DetailButton("建议记录痛经", "", PeriodIcon, !busy) { display("painProposal") }
                                            if (partner.optBoolean("canSelfReport")) {
                                                DetailButton("发送表现自评", "", CoupleIcon, !busy) { display("selfReport") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        !enabled && profile != null -> item {
                            Box(margin.padding(top = 16.dp)) {
                                PrimaryButton(onClick = { change("/settings", json("disabled" to false)) },
                                    modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("重新启用") }
                            }
                        }
                        else -> item {
                            Column(margin, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (selected > today) {
                                    if (dayMark == PeriodMark.WINDOW || dayMark == PeriodMark.OVULATION) {
                                        Text("日期仅供参考，不能用于避孕。", color = Muted)
                                    } else if (forecast != null) {
                                        GardenButton("查看估算依据", Icons.Filled.Info, Modifier.fillMaxWidth(), !busy) { display("forecast") }
                                    }
                                } else {
                                    if (period != null) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(if (active && period == latest) "这次经期" else "经期记录", style = MaterialTheme.typography.titleMedium)
                                                Text(period.start.monthDayLabel() + (period.end?.let { " – ${it.monthDayLabel()}" }
                                                    ?: if (active && period == latest) " 至今" else " 开始"), color = Muted)
                                            }
                                            TextButton(enabled = !busy, onClick = { editEntry(period.id) }) { Text("修改") }
                                        }
                                    }
                                    if (action != null) {
                                        val label = when (action) {
                                            "start" -> "记录本次经期"
                                            "end" -> "月经结束了"
                                            "correct" -> "修改结束日期"
                                            "fillEnd" -> "补记结束日期"
                                            else -> "补记 ${selected.monthDayLabel()} 开始的经期"
                                        }
                                        GardenButton(label, if (action == "end") Icons.Filled.Check else PeriodIcon,
                                            Modifier.fillMaxWidth(), !busy, true, ::cycleAction)
                                    }
                                    if (selected == today && (entries.isEmpty() || active && entries.size == 1)) {
                                        GardenButton("补记上次经期", CalendarIcon, Modifier.fillMaxWidth(), !busy) { openDates("past") }
                                    }
                                    if (profile == null && hasPartner) {
                                        TextButton(enabled = !busy, onClick = { display("setupInvite") }) { Text("请伴侣代填") }
                                    }
                                    if (enabled) {
                                        DetailButton("经期记录", latest?.start?.monthDayLabel().orEmpty(), ClockIcon, !busy) {
                                            page = "history"; error = null
                                        }
                                        PeriodDayCard(selected, today, period, note, busy, edit = { display("quick:$it") },
                                            share = if (sharing && note != null) ({ display("share:$selectedDay") }) else null)
                                    }
                                }
                                if (selected == today && sharing) {
                                    PeriodLetterCard(mail.letter, busy, cardSent,
                                        reply = if (mail.letter?.incoming == true) ({ display("reply:$it") }) else null,
                                        request = if (canRequest) ({ display("request") }) else null)
                                }
                                if (selected == today && latest?.end == today) {
                                    TextButton(onClick = { display("undoEnd") }, enabled = !busy) { Text("撤销结束") }
                                }
                                if (mayAdvance) TextButton(onClick = { display("advance") }, enabled = !busy) { Text("提前本次经期") }
                                if (selected == today && period == null && latest?.end?.let { it < today } == true) {
                                    TextButton(onClick = { editEntry(latest.id, correction = true) }, enabled = !busy) { Text("修改最近结束日期") }
                                }
                                if (period?.start == selected) TextButton(onClick = { display("cancel:${period.id}") }, enabled = !busy) {
                                    Text("取消这段经期", color = Terracotta)
                                }
                            }
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp))
        }
    }

    if (page == "history") PeriodHistory(entries, sharing, busy,
        close = { page = ""; error = null }, add = { openDates("past") }, edit = { editEntry(it) },
        delete = { display("deleteEntry:$it") }, share = { display("share:$it") })
    if (page in listOf("settings", "sharing") && profile != null) PeriodSettingsPage(profile, page == "sharing", enabled,
        sharing, revokePending, busy, error.takeIf { overlay.isEmpty() }, lead = PeriodReminders.leadDays(context, session.id),
        reminderNotificationsEnabled = reminderNotificationsEnabled, openNotificationSettings = ::openReminderNotificationSettings,
        close = { page = if (page == "sharing") "settings" else ""; error = null },
        showSharing = { page = "sharing" }, show = ::display, update = { path, body -> change(path, body) },
        revoke = { repo.revokePeriodSharing(); revokePending = true; refresh() },
        calendarPending = calendarPending, changeCalendarSharing = { on ->
            if (on) display("calendarGrant")
            else {
                repo.requestCalendarRevoke(session.id)
                calendarPending = true
            }
        }, reminder = { on ->
            change("", periodConfiguration(profile).put("reminder", on)) {
                reminderNotificationsEnabled = PeriodReminders.canNotify(context)
                if (on && !reminderNotificationsEnabled) {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        reminderPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else openReminderNotificationSettings()
                }
            }
        })

    var managingIntimacy by rememberSaveable(overlay) { mutableStateOf(false) }
    val overlayType = overlay.substringBefore(':')
    val itemKey = overlay.substringAfter(':', "")
    if (managingIntimacy && overlayType == "quick") PeriodIntimacySheet(selected, today, dailyIntimacy, sharing, busy, error,
        close = { if (!busy) { managingIntimacy = false; error = null } }, clearError = { error = null },
        save = { id, record ->
            change("/intimacy/$id", record) {
                managingIntimacy = false
            }
        },
        share = { id -> send("intimacy", json("record" to id)) },
        delete = { id, done -> change("/intimacy/$id", method = "DELETE", done = done) })
    key(overlay) {
        when (overlayType) {
            "forecast" -> if (projection != null) ForecastDetails(projection, ::closeOverlay) {
                closeOverlay()
                page = "history"
            }
            "month" -> PanelSheet("经期日历", ::closeOverlay, !busy, action = {
                TextButton(onClick = {
                    openDates("past", selected.takeIf { YearMonth.from(it) == month && it < today && period == null })
                    monthText = minOf(month, YearMonth.from(today)).toString()
                }, enabled = !busy) { Text("补记经期") }
            }) {
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .padding(horizontal = PageMargin)) {
                    MonthCalendar(today, selected, month, remember(month, entries) { recordedDays(month, entries) },
                        forecast, notes.keys, intimateDays, pending = pendingDays, move = { monthText = it.toString() },
                        select = { select(it); closeOverlay() })
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GardenButton("回到今天", ClockIcon, Modifier.weight(1f), !busy) { select(today); closeOverlay() }
                    if (enabled) GardenButton("经期历史", CalendarIcon, Modifier.weight(1f), !busy) { closeOverlay(); page = "history" }
                }
            }
            "quick" -> if (enabled) PeriodQuickEntry(selected, today, note, period != null, itemKey, busy, error,
                ::closeOverlay, delete = { change("/day/$selectedDay", method = "DELETE") },
                records = dailyIntimacy, manage = { managingIntimacy = true },
                combined = snapshot?.optBoolean("combinedEntry") == true) { changes, detail ->
                task("记录未保存，请重试") {
                    if (snapshot?.optBoolean("dayPatch") == true) {
                        val payload = json()
                        if (changes.isNotEmpty()) payload.put("patch", JSONObject(changes))
                        if (detail != null) payload.put("intimacy", detail)
                        load(repo.calendar("PUT", "/day/$selectedDay", payload))
                    } else {
                        // Older servers only validate canonical levels one field at a time.
                        for ((field, value) in changes) {
                            if (notes[selectedDay]?.optString(field).orEmpty() != value) {
                                load(repo.calendar("PUT", "/day/$selectedDay", json("field" to field, "value" to value, "canonical" to true)))
                            }
                        }
                    }
                    display("")
                    notify("记录已保存")
                }
            }
            "calendarGrant" -> ConfirmDialog("向伴侣共享全部经期日期和周期预测（含排卵估算）？",
                label = "开启共享", onDismiss = ::closeOverlay, working = busy, error = error, destructive = false) {
                task("未能开启共享，请联网后重试") {
                    repo.grantCalendarSharing(session.id)
                    load(repo.calendar())
                    display("")
                }
            }
            "entry", "correct", "proposal" -> {
                val draft = entries.firstOrNull { it.id == itemKey }
                val proposing = overlayType == "proposal"
                val start = entryStart?.let(LocalDate::parse) ?: today
                PeriodEntryEditor(draft, today, busy, error, ::closeOverlay,
                    title = when {
                        proposing -> "代填建议"
                        overlayType == "correct" -> if (draft?.end == null) "补记结束日" else "修改结束日期"
                        else -> "经期记录"
                    },
                    saveLabel = if (proposing) "发送" else "保存", canSubmit = !proposing || partner != null,
                    initial = start, endingOnly = overlayType == "correct", active = active && draft == latest, proposal = proposing,
                    note = notes[(draft?.start ?: start).toString()],
                    conflict = { from, end, unknown ->
                        val through = end ?: if (unknown) from else today
                        if (proposing || (draft != null && draft.start == from && draft.end == end && draft.endUnknown == unknown)) null
                        else entries.firstOrNull { it.id != itemKey && it.start <= through && it.through(today, active && it == latest) >= from }
                    }, openConflict = if (proposing) null else ({ editEntry(it.id) })) { data ->
                    if (proposing) send("proposal", data, openChat = false) else change("/entry/$itemKey", data)
                }
            }
            "field" -> PeriodFieldEditor(itemKey, note?.optString(itemKey).orEmpty(), busy, error, ::closeOverlay,
                title = periodDayFieldLabel(itemKey, dayMark == PeriodMark.ACTUAL)) { value ->
                change("/day/$selectedDay", json("field" to itemKey, "value" to value, "canonical" to true))
            }
            "selfRating", "selfReport", "painProposal" -> {
                val rating = overlayType != "painProposal"
                PeriodFieldEditor(if (rating) "performance" else "pain", "", busy, error, ::closeOverlay,
                    title = if (rating) "今天的表现" else "建议记录痛经", allowClear = false) { value ->
                    send(if (overlayType == "selfRating") "performance" else overlayType, json("day" to date, "value" to value),
                        openChat = overlayType == "selfReport")
                }
            }
            "care", "request", "reply" -> PeriodTextComposer(overlayType == "request", busy,
                if (overlayType == "care") partner != null else sharing, error, ::closeOverlay,
                preset = if (overlayType == "care") preset else "") { text ->
                if (overlayType == "request") send("request", json("text" to text))
                else if (overlayType == "care" && itemKey.isBlank() && mail.letter == null &&
                    mail.record == null && snapshot?.optBoolean("careLetter") == true) {
                    send("care", json("partner" to true, "text" to text))
                } else task("关心未能发送，请重试") {
                    activity = repo.periodActivity()
                    if (overlayType == "care" && activity?.optJSONObject("partner") == null) throw IllegalStateException()
                    val link = itemKey.ifBlank { mail.letter?.id ?: mail.record?.id.orEmpty() }
                    val id = repo.enqueue("text", text, reply = link)
                    display("")
                    cardSent(id)
                }
            }
            "number" -> if (profile != null) {
                val range = when (itemKey) { "cycle" -> 17..60; "duration" -> 3..15; else -> 0..7 }
                val current = if (itemKey == "lead") PeriodReminders.leadDays(context, session.id) else profile.optInt(itemKey)
                PeriodNumberSheet(when (itemKey) { "cycle" -> "周期长度"; "duration" -> "经期时长"; else -> "提前提醒" },
                    range, current, close = ::closeOverlay, busy = busy, error = error) { value ->
                    if (itemKey != "lead") change("", periodConfiguration(profile).put(itemKey, value))
                    else {
                        PeriodReminders.setLeadDays(context, session.id, value)
                        PeriodReminders.replace(context, next?.toString().orEmpty(), profile.optInt("cycle"), value)
                        display("")
                    }
                }
            }
            "share" -> {
                val entry = entries.firstOrNull { it.id == itemKey }
                PeriodSharePreview(notes[itemKey], entry, sharing, busy, error, ::closeOverlay) { fields ->
                    if (entry != null) send("record", json("entry" to itemKey))
                    else send("record", json("day" to itemKey).put("fields", JSONArray(fields)))
                }
            }
            "sharePicker" -> ActionSheet(::closeOverlay) {
                LazyColumn(contentPadding = PaddingValues(PageMargin), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text("选择记录发送", style = MaterialTheme.typography.titleLarge) }
                    items(notes.keys.toList(), key = { "note:$it" }) {
                        DetailButton("每日记录", LocalDate.parse(it).monthDayLabel(), CalendarIcon) { display("share:$it") }
                    }
                    items(entries, key = { it.id }) {
                        DetailButton("经期记录", it.start.monthDayLabel(), CalendarIcon) { display("share:${it.id}") }
                    }
                }
            }
            "undoEnd" -> if (latest?.end == today) {
                ConfirmDialog("撤销今天的结束记录？", label = "撤销结束", destructive = false,
                    working = busy, error = error, onDismiss = ::closeOverlay) {
                    change("/entry/${latest.id}", json("start" to latest.start.toString(), "end" to "", "endUnknown" to false))
                }
            }
            "start", "end", "past" -> if (ready) {
                val announce = sharing && profile?.optBoolean(if (overlayType == "start") "autoStart" else "autoEnd") == true
                PeriodDateEntry(today, overlayType, entryStart?.let(LocalDate::parse), month, entries, active, announce, busy, error,
                    ::closeOverlay) { start, end ->
                    val ongoing = overlayType == "start"
                    val body = json("start" to start.toString(), "end" to end?.toString().orEmpty())
                    if (profile == null) {
                        body.put("cycle", 28).put("duration", 5).put("ongoing", ongoing).put("reminder", false)
                        change("", body) { display(""); select(today) }
                    } else {
                        val id = if (overlayType == "end") latest?.id ?: return@PeriodDateEntry else draftId
                        if (overlayType != "past") body.put("confirm", overlayType)
                        body.put("endUnknown", !ongoing && end == null)
                        change("/entry/$id", body) { display(""); select(today); notify("经期记录已保存") }
                    }
                }
            }
            "advance" -> ConfirmDialog("${latest?.start?.monthDayLabel()} → ${selected.monthDayLabel()}，提前本次经期？",
                label = "确认", destructive = false, working = busy, error = error, onDismiss = ::closeOverlay) {
                advancePeriod()
            }
            "deleteEntry", "cancel" -> {
                val title = when (overlayType) {
                    "cancel" -> "取消这段经期？"
                    else -> "删除这条经期记录？"
                }
                val path = "/entry/$itemKey"
                ConfirmDialog(title, onDismiss = ::closeOverlay, working = busy, error = error) { change(path, method = "DELETE") }
            }
            "disable" -> ConfirmDialog("关闭后暂停提醒和共享，保留个人记录。", label = "关闭",
                onDismiss = ::closeOverlay, working = busy, error = error) {
                change("/settings", json("disabled" to true)) { page = ""; display("") }
            }
            "invite", "setupInvite", "opened", "quiz" -> {
                val label = when (overlayType) {
                    "invite" -> "邀请伴侣启用经期日历"
                    "setupInvite" -> "请伴侣帮忙填写资料"
                    "opened" -> "告知伴侣你已启用经期日历"
                    else -> "邀请伴侣回答周期三题"
                }
                ConfirmDialog(label, label = "发送", destructive = false, onDismiss = ::closeOverlay, working = busy, error = error) {
                    send(if (overlayType == "setupInvite") "setup" else overlayType)
                }
            }
            "review" -> PeriodReview(repo, itemKey, today, ::closeOverlay, changed = {
                refresh()
                if (it == "performance") notify("已确认伴侣表现")
            }, cardSent = cardSent)
            "feedback" -> PeriodFeedbackForm(repo, ::closeOverlay) {
                closeOverlay()
                page = ""
                notify("反馈已提交")
            }
            "guide" -> {
                val dismiss = {
                    if (!busy) {
                        if (enabled && profile?.optBoolean("seenGuide") == false) change("/settings", json("seenGuide" to true))
                        else closeOverlay()
                    }
                }
                ActionSheet(dismiss, dismissEnabled = !busy) {
                    Column(Modifier.fillMaxWidth().padding(PageMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("查看和记录经期", style = MaterialTheme.typography.titleLarge)
                        Text("左右滑动花瓣环切换月份，点花瓣选日，点环心打开月历。")
                        Text("实心红瓣表示已记录的经期，虚线红瓣表示预计经期。绿叶表示排卵参考范围，金色花瓣表示预计排卵日。", color = Muted)
                        PrimaryButton(onClick = dismiss, modifier = Modifier.fillMaxWidth(), working = busy) { Text("完成") }
                        error?.let { Text(it, color = Terracotta) }
                    }
                }
            }
        }
    }
}

private fun canOfferCare(active: Boolean, next: LocalDate?, today: LocalDate): Boolean =
    active || (next != null && next > today && next <= today.plusDays(7))

internal fun periodConfiguration(profile: JSONObject) = json(
    "cycle" to profile.optInt("cycle"), "duration" to profile.optInt("duration"), "reminder" to profile.optBoolean("reminder"),
)

@Composable
internal fun periodOnline(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    var online by remember(manager) { mutableStateOf(manager.activeNetwork != null) }
    DisposableEffect(manager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { online = true }
            override fun onLost(network: Network) { online = manager.activeNetwork != null }
        }
        manager.registerDefaultNetworkCallback(callback)
        onDispose { manager.unregisterNetworkCallback(callback) }
    }
    return online
}

internal suspend fun periodAttempt(fallback: String, action: suspend () -> Unit): String? = try {
    attempt(fallback) {
        try {
            action()
        } catch (failure: ServerError) {
            val detail = runCatching { JSONObject(failure.detail).optString("message") }.getOrDefault("")
            val message = when (detail) {
                "period_overlap" -> "所选日期与已有经期重叠，请调整日期"
                "cycle_range" -> "周期须为 17–60 天"
                "duration_range" -> "经期时长须为 3–15 天"
                "quiz_pending" -> "已发出答题邀请，等待伴侣作答"
                "quiz_no_start" -> "记录经期开始日后即可发起答题"
                "setup_pending" -> "已有一条待处理的代填邀请"
                "performance_unavailable" -> "今天的自评已失效"
                else -> throw failure
            }
            throw PeriodFeedback(message)
        }
    }
} catch (failure: PeriodFeedback) { failure.message }

private class PeriodFeedback(message: String) : RuntimeException(message)
