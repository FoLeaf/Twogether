package app.couplespace.twogether

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
internal fun recordSky() = lerp(Color(0xFFCBEAF2), Color(0xFF302C54), LocalDusk.current)

internal fun journalDay(day: String, created: String): LocalDate? =
    day.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?: recordCreatedAt(created)?.toLocalDate()

internal fun JSONObject.journalDate() = journalDay(optString("day"), optString("created"))

internal fun LocalDate.longRecordDate() = "${year}年" + monthDayLabel()
internal fun LocalDate.weekName() = "周" + "一二三四五六日"[dayOfWeek.value - 1]

@Composable
internal fun RecordWorkspace(
    repo: CoupleRepository, data: ScreenData, tab: RecordTab, activePage: Boolean, change: (RecordTab) -> Unit,
    locate: LocalDate?, located: () -> Unit, savedEntry: String?, entryShown: () -> Unit,
    canAdd: Boolean, uploading: Boolean, add: () -> Unit, pending: @Composable () -> Unit,
    write: () -> Unit, journal: (String) -> Unit, browse: (String, Int) -> Unit,
    view: (AlbumSelection) -> Unit, day: (LocalDate) -> Unit,
    editDate: (String) -> Unit, deleteDate: (JSONObject) -> Unit,
    picker: AlbumMediaPicker,
) {
    val journalList = rememberLazyListState()
    val galleryList = rememberLazyListState()
    val booksList = rememberLazyListState()
    val datesList = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var direction by remember { mutableIntStateOf(0) }
    var calendar by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(GalleryFilter(upload = repo.albumOption("sort") == "upload")) }
    var filtering by remember { mutableStateOf(false) }
    var listing by rememberSaveable { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var book by rememberSaveable { mutableStateOf<String?>(null) }
    var special by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val album = data.items("album")
    val journals = data.items("journals")
    val byDay = remember(journals) { journals.asReversed().groupBy { it.journalDate() } }
    val entries = remember(byDay) { byDay.entries.sortedByDescending { it.key }.flatMap { it.value } }
    val today = LocalDate.now()
    val dates = data.items("dates")
    var sharedDate by remember { mutableStateOf<LocalDate?>(null) }
    val events = remember(dates, today) { dates.groupBy { it.nextDate(today) }.toSortedMap().values.flatten() }
    val grouped = remember(album, filter, revision, if (filter.offline) data.mediaVersion else 0, tab == RecordTab.ALBUM) {
        if (tab == RecordTab.ALBUM) filter.grouped(repo,data) else emptyMap()
    }
    val offsets = remember(grouped) {
        var index = 1 // upload tasks
        grouped.mapValues { (_, list) -> index.also { index += 1 + (list.size + 2) / 3 } }
    }
    val days = remember(tab, grouped, byDay, events, today) {
        when (tab) {
            RecordTab.JOURNAL -> byDay.keys.filterNotNull()
            RecordTab.ALBUM -> grouped.keys.filterNotNull()
            RecordTab.DATES -> events.map { it.nextDate(today) }.distinct()
            else -> emptyList()
        }
    }
    val current by remember(tab, days, offsets, entries, today) {
        derivedStateOf {
            when (tab) {
                RecordTab.JOURNAL -> entries.getOrNull(journalList.firstVisibleItemIndex)?.journalDate()
                RecordTab.ALBUM -> {
                    val item = galleryList.firstVisibleItemIndex
                    val at = days.binarySearch { offsets.getValue(it).compareTo(item) }
                    days.getOrNull(if (at >= 0) at else -at - 2)
                }
                else -> null
            } ?: days.firstOrNull() ?: today
        }
    }
    fun switch(next: RecordTab) {
        if (next != tab) {
            direction = pageDirection(tab.ordinal, next.ordinal)
            change(next)
        }
    }
    fun applyFilter(next: GalleryFilter) {
        filter = next
        repo.albumOption("sort", if (next.upload) "upload" else "capture")
        scope.launch { galleryList.scrollToItem(0) }
    }
    LaunchedEffect(savedEntry, entries) {
        val id = savedEntry ?: return@LaunchedEffect
        book = null
        val index = entries.indexOfFirst { it.id == id }
        if (index >= 0) journalList.scrollToItem(index)
        entryShown()
    }
    LaunchedEffect(locate, filter, offsets, tab) {
        if (tab != RecordTab.ALBUM) return@LaunchedEffect
        val target = locate ?: return@LaunchedEffect
        book = null
        if (filter != GalleryFilter()) {
            filter = GalleryFilter()
        } else {
            offsets[target]?.let { galleryList.scrollToItem(it) }
            located()
        }
    }
    val threshold = with(LocalDensity.current) { 34.dp.roundToPx() }
    val compact by remember(galleryList, threshold) {
        derivedStateOf {
            galleryList.firstVisibleItemIndex > 1 ||
                (galleryList.firstVisibleItemIndex == 1 && galleryList.firstVisibleItemScrollOffset >= threshold)
        }
    }
    var picking by remember(tab) { mutableStateOf(false) }
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 680.dp }
    val height = if (short) 122.dp else 142.dp
    val dusk = LocalDusk.current
    val field = lerp(Color(0xFFE4EFB9), Color(0xFF363655), dusk)
    val galleryTab = tab == RecordTab.ALBUM
    Column(Modifier.fillMaxSize().background(if (galleryTab) Linen else field).pointerInput(tab) {
        var dx = 0f
        detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
            if (kotlin.math.abs(dx) >= 54.dp.toPx())
                RecordTab.entries.getOrNull(tab.ordinal + if (dx < 0) 1 else -1)?.let(::switch)
        }) { _, movement -> dx += movement }
    }) {
        RecordHeader(height, galleryTab, compact && galleryTab, picking, current, days.isNotEmpty(),
            filter, ::applyFilter, { filtering = true }, { calendar = true }) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                for (section in RecordTab.entries) {
                    val active = section == tab
                    Box(Modifier.weight(if (section.label.length == 2) 1f else 1.33f).height(48.dp)
                        .selectable(active, role = Role.Tab) { switch(section) }, contentAlignment = Alignment.Center) {
                        Text(section.label, color = if (active) Ink else Muted,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            fontSize = if (active) 21.sp else 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (active) Box(Modifier.align(Alignment.BottomCenter).size(24.dp,4.dp).background(Rose,CircleShape))
                    }
                }
                Spacer(Modifier.width(12.dp))
                IconButton(onClick = {
                    when (tab) {
                        RecordTab.JOURNAL -> write()
                        RecordTab.ALBUM -> add()
                        RecordTab.BOOKS -> creating = true
                        RecordTab.DATES -> editDate("new")
                    }
                }, enabled = tab != RecordTab.ALBUM || canAdd) {
                    Box(Modifier.size(36.dp).background(Rose, CircleShape), contentAlignment = Alignment.Center) {
                        if (tab == RecordTab.ALBUM && uploading)
                            CircularProgressIndicator(Modifier.size(20.dp),color=MaterialTheme.colorScheme.onPrimary,strokeWidth=2.dp)
                        else Icon(if (tab == RecordTab.JOURNAL) Icons.Outlined.Edit else Icons.Default.Add,
                            tab.addLabel, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
            if (!galleryTab) Row(Modifier.padding(start = 10.dp, top = 53.dp), verticalAlignment = Alignment.CenterVertically) {
                if (tab == RecordTab.BOOKS) TextButton({ listing = !listing }) {
                    Icon(if (listing) PictureIcon else Icons.AutoMirrored.Filled.List, null, Modifier.size(19.dp), tint = Ink)
                    Text(if (listing) " 封面视图" else " 列表视图", color = Ink)
                } else TextButton({ calendar = true }, enabled = days.isNotEmpty()) {
                    if (tab == RecordTab.DATES) Icon(CalendarIcon, null, Modifier.size(17.dp), tint = Ink)
                    Text(if (tab == RecordTab.DATES) " 特别日历" else "${current.year}年${current.monthValue}月",
                        fontSize = if (tab == RecordTab.DATES) 15.sp else 18.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                    if (days.isNotEmpty()) Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(19.dp), tint = Ink)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(SheetShape).background(Linen)) {
            val area = Modifier.fillMaxSize().then(if (direction == 0) Modifier else Modifier.gardenEntry(tab, direction, 16, 190))
            when (tab) {
                RecordTab.JOURNAL -> LazyColumn(area, state = journalList, contentPadding = PaddingValues(14.dp,14.dp,14.dp,LocalBottomClearance.current + 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (entries.isEmpty()) item { RecordEmpty("还没有日记", "写日记", write) }
                    items(entries,key = { it.id }) { row ->
                        JournalCard(repo,data,row,{ journal(row.id) }) { browse(row.id,it) }
                    }
                }
                RecordTab.ALBUM -> Gallery(repo, data, galleryList, area, activePage, grouped, byDay, filter, ::applyFilter,
                    { picking = it }, view, day, { revision++ }, pending)
                RecordTab.BOOKS -> PhotoBooks(repo, data, booksList, area, listing, { book = it }, view, { creating = true })
                RecordTab.DATES -> LazyColumn(area, state = datesList, contentPadding = PaddingValues(14.dp,14.dp,14.dp,LocalBottomClearance.current + 14.dp)) {
                    if (events.isEmpty()) item { RecordEmpty("还没有特别日", "添加特别日") { editDate("new") } }
                    itemsIndexed(events, key = { _, e -> e.id }) { i, row ->
                        SpecialRow(row, today, i, events.lastIndex) { special = row.id }
                    }
                }
            }
        }
    }
    if (!activePage) return
    if (filtering) FilterSheet(repo, data, filter, { filtering = false }) { applyFilter(it); filtering = false }
    if (calendar && days.isNotEmpty()) RecordCalendar(tab, days, current, { calendar = false },
        cover = { date, modifier ->
            when (tab) {
                RecordTab.ALBUM -> grouped[date]?.firstOrNull()?.let { AlbumTile(repo,data,it,modifier, plain=true) }
                RecordTab.JOURNAL -> byDay[date]?.firstOrNull { it.filenames("photos").isNotEmpty() }?.let {
                    JournalPhoto(repo,data,it,0,modifier,null)
                }
                else -> Unit
            }
        }) { date ->
        calendar = false
        scope.launch {
            when (tab) {
                RecordTab.JOURNAL -> journalList.scrollToItem(entries.indexOfFirst { it.journalDate() == date }.coerceAtLeast(0))
                RecordTab.ALBUM -> galleryList.scrollToItem(offsets[date] ?: 0)
                RecordTab.DATES -> {
                    val index = events.indexOfFirst { it.nextDate(today) == date }
                    if (index >= 0) {
                        datesList.scrollToItem(index)
                        if (events.count { it.nextDate(today) == date } > 1) sharedDate = date
                        else special = events[index].id
                    }
                }
                else -> Unit
            }
        }
    }
    sharedDate?.let { date ->
        PanelSheet(date.longRecordDate(), { sharedDate = null }) {
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal=PageMargin)) {
                items(events.filter { it.nextDate(today)==date },key={it.id}) { event ->
                    TextButton({ sharedDate=null;special=event.id },Modifier.fillMaxWidth()) {
                        Text(event.optString("title"),Modifier.weight(1f),textAlign=androidx.compose.ui.text.style.TextAlign.Start)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)
                    }
                }
            }
        }
    }
    if (creating) BookEditor(repo, data, close = { creating = false }, onCreated = {
        creating = false
        scope.launch { booksList.scrollToItem(0) }
    })
    val currentBook = book?.let { id -> data.items("photo_books").firstOrNull { it.id == id } }
    book?.let { id -> BookDetail(repo, data, id, view, picker, close = { book = null; revision++ }) }
    if (activePage && picker.items.isNotEmpty()) {
        AlbumUploadSheet(repo,picker.items,picker.destination(repo,currentBook),picker::submitted)
    }
    special?.let { id ->
        events.firstOrNull { it.id == id }?.let { row ->
            EventSheet(repo, data, row, today, close = { special = null },
                edit = { special = null; editDate(id) },
                delete = { special = null; deleteDate(row) },
                open = { special = null; day(it) })
        }
    }
}

@Composable
internal fun RecordEmpty(label: String, action: String, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = Muted)
        TextButton(click) { Text(action) }
    }
}

@Composable
private fun JournalCard(repo: CoupleRepository, data: ScreenData, entry: JSONObject, open: () -> Unit, browse: (Int) -> Unit) {
    val mine = entry.optString("owner") == data.session?.id
    val author = if (mine) "我" else LocalPortraits.current.partner.name
    val time = recordCreatedAt(entry.optString("created"))?.format(DateTimeFormatter.ofPattern("HH:mm"))
    val count = entry.filenames("photos").size
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = Panel, color = Paper, shadowElevation = 2.dp) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 43.dp), verticalAlignment = Alignment.CenterVertically) {
                GardenAvatar(mine, Modifier.size(36.dp))
                Column(Modifier.weight(1f).padding(start = 9.dp)) {
                    Text(author, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(recordDateLabel(entry.journalDate()), time).joinToString(" · "),
                        color = Muted, style = MaterialTheme.typography.labelMedium)
                }
                entry.optString("place").takeIf { it.isNotBlank() }?.let { place ->
                    Icon(Icons.Outlined.LocationOn,null,Modifier.size(15.dp),tint=Muted)
                    Text(place,Modifier.widthIn(max=85.dp).padding(end=5.dp),color=Muted,fontSize=13.sp,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "日记详情", tint = Muted)
            }
            if (count > 0) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth().aspectRatio(1.82f).clip(ControlShape), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    JournalPhoto(repo, data, entry, 0, Modifier.weight(if (count >= 3) 1.65f else 1f).fillMaxHeight(), browse)
                    if (count >= 2) Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (idx in 1 until minOf(count,3)) Box(Modifier.fillMaxWidth().weight(1f)) {
                            JournalPhoto(repo,data,entry,idx,Modifier.matchParentSize(),browse)
                            if (idx == 2 && count > 3) Box(Modifier.matchParentSize().background(Color.Black.copy(.4f)), contentAlignment = Alignment.Center) {
                                Text("+${count-3}", color = Color.White)
                            }
                        }
                    }
                }
            }
            entry.optString("body").takeIf { it.isNotBlank() }?.let {
                Text(it, Modifier.padding(top = 9.dp), style = LetterStyle.copy(fontSize = 17.sp, lineHeight = 28.sp),
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RecordHeader(
    height: Dp, gallery: Boolean, compact: Boolean, picking: Boolean, current: LocalDate,
    hasDates: Boolean, filter: GalleryFilter, apply: (GalleryFilter) -> Unit,
    filters: () -> Unit, calendar: () -> Unit, navigation: @Composable BoxScope.() -> Unit,
) {
    // Only this scope reads animated values. The gallery keeps its scroll state and item keys.
    val progress by animateFloatAsState(if (compact) 1f else 0f, tween(205), label = "图库工具栏")
    val t = if (gallery) progress else 0f
    val landscape = height - (height - 54.dp) * t
    val artHeight = if (height < 140.dp) 84.dp else 103.dp
    val base = lerp(Color(0xFFFFFFE3),Color(0xFF524471), LocalDusk.current)
    val sky = recordSky()
    val end = lerp(base,Linen,t)
    val toolsHeight = if (gallery && !picking) 55.dp - 7.dp * t else if (gallery) 48.dp * t else 0.dp
    val grass = lerp(Color(0xFFE4EFB9), Color(0xFF363655), LocalDusk.current)
    Box(Modifier.fillMaxWidth().height(landscape + toolsHeight).background(lerp(grass,Linen,t))) {
        Box(Modifier.fillMaxWidth().height(landscape).clipToBounds()
            .background(Brush.verticalGradient(listOf(sky,end)))) {
            if (t < 1f) Image(painterResource(if (LocalNight.current) R.drawable.record_garden_night else R.drawable.record_garden_day),
                null,Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(artHeight)
                    .graphicsLayer { alpha = 1f - t },contentScale = ContentScale.FillBounds)
        }
        if (gallery && !picking) {
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(toolsHeight)
                .background(Linen,SheetShape).padding(start = 12.dp + 88.dp * t, end = 8.dp - 5.dp * t),
                verticalAlignment = Alignment.CenterVertically) {
                GalleryTools(filter, t, apply, filters)
            }
        }
        navigation()
        if (gallery) {
            val narrow = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() < 346.dp }
            Row(Modifier.padding(start = 21.dp - 13.dp*t,top=53.dp).height(48.dp)
                .clip(CircleShape).clickable(enabled=hasDates,role=Role.Button,onClick=calendar),
                verticalAlignment=Alignment.CenterVertically) {
                val small = narrow || LocalDensity.current.fontScale > 1.09f
                val date = if(small && t > .55f) current.monthDayLabel() else "${current.year}年${current.monthValue}月"
                Text(date, fontSize=(18f - 5f*t).sp, color=Ink, fontWeight=FontWeight.SemiBold, maxLines=1)
                if (hasDates) Icon(Icons.Default.KeyboardArrowDown,"照片月历",Modifier.size(19.dp - 3.dp*t),tint=Ink)
            }
        }
    }
}
