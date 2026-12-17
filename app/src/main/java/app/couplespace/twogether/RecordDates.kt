package app.couplespace.twogether

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

@Composable
internal fun RecordCalendar(tab: RecordTab, days: List<LocalDate>, current: LocalDate, close: () -> Unit,
                           cover: @Composable (LocalDate, Modifier) -> Unit, open: (LocalDate) -> Unit) {
    val months = remember(days) { days.map { YearMonth.from(it) }.distinct().sorted() }
    var month by remember(months) { mutableStateOf(YearMonth.from(current).takeIf { it in months } ?: months.first()) }
    var menu by remember { mutableStateOf(false) }
    val index = months.indexOf(month)
    val dates = remember(days) { days.toSet() }
    PanelSheet(if (tab == RecordTab.DATES) "特别日历" else if (tab == RecordTab.ALBUM) "照片月历" else "日记月历", close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 10.dp).padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton({ month = months[index-1] }, enabled = index > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft,"上一个月") }
                Box {
                    TextButton({ menu = true }) {
                        Text("${month.year}年${month.monthValue}月", fontSize = 18.sp)
                        Icon(Icons.Default.KeyboardArrowDown,null)
                    }
                    DropdownMenu(menu, { menu = false }) {
                        months.asReversed().forEach { option ->
                            DropdownMenuItem(text = { Text("${option.year}年${option.monthValue}月") },
                                onClick = { month = option; menu = false })
                        }
                    }
                }
                IconButton({ month = months[index+1] },enabled = index >= 0 && index < months.lastIndex) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,"下一个月")
                }
            }
            Row { for (c in "一二三四五六日") Text(c.toString(),Modifier.weight(1f).padding(vertical = 8.dp),
                color = Muted,textAlign = TextAlign.Center,style = MaterialTheme.typography.labelMedium) }
            val start = month.atDay(1).dayOfWeek.value - 1
            repeat((start + month.lengthOfMonth() + 6)/7) { week ->
                Row {
                    repeat(7) { col ->
                        val num = 1 + week*7 + col - start
                        val cell = Modifier.weight(1f).height(49.dp)
                        if (num !in 1..month.lengthOfMonth()) Spacer(cell)
                        else {
                            val date = month.atDay(num)
                            val enabled = date in dates
                            val outline = if (date == current) Modifier.border(2.dp, Rose, RoundedCornerShape(13.dp)) else Modifier
                            Box(cell.then(outline).clip(RoundedCornerShape(13.dp)).clickable(enabled) { open(date) }
                                .padding(3.dp).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                                if (enabled) {
                                    Box(Modifier.matchParentSize().background(Rose))
                                    cover(date, Modifier.matchParentSize())
                                    Box(Modifier.matchParentSize().background(Color.Black.copy(.41f)))
                                }
                                Text("$num", color = if (enabled) Color.White else Muted,
                                    fontWeight = if (enabled) FontWeight.Bold else FontWeight.Normal, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
            FilledTonalButton({ open(if (tab == RecordTab.DATES) days.min() else days.max()) },
                Modifier.padding(top=12.dp).fillMaxWidth().heightIn(min=48.dp)) {
                Text(if (tab == RecordTab.DATES) "最近的特别日" else "回到最新")
            }
        }
    }
}

private fun JSONObject.sticker() = when {
    optString("kind") == "birthday" -> R.drawable.record_cake
    "旅行" in optString("title") -> R.drawable.record_ticket
    "家" in optString("title") -> R.drawable.record_house
    "约会" in optString("title") -> R.drawable.record_flower
    "海" in optString("title") -> R.drawable.record_waves
    else -> R.drawable.record_rings
}

@Composable
internal fun SpecialRow(row: JSONObject, today: LocalDate, i: Int, last: Int, click: () -> Unit) {
    val next = row.nextDate(today)
    val count = daysUntil(next,today)
    val title = row.getString("title")
    if (i == 0) {
        Row(Modifier.padding(bottom=14.dp).fillMaxWidth().clip(Panel)
            .background(Brush.linearGradient(listOf(Paper,MaterialTheme.colorScheme.tertiaryContainer)))
            .clickable(onClick=click).padding(19.dp),verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (count != 0L) Text("还有 ", Modifier.alignByBaseline(), color=Rose)
                    Text(if (count == 0L) "今天" else "$count", Modifier.alignByBaseline(), fontSize = 46.sp,
                        lineHeight = 60.sp, fontWeight = FontWeight.Bold, color=Rose)
                    if (count != 0L) Text(" 天", Modifier.alignByBaseline(), color=Rose)
                }
                Text(next.longRecordDate()+"　"+next.weekName(), color = Muted, fontSize = 13.sp)
            }
            Box(Modifier.size(105.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.matchParentSize()) {
                    val colors = listOf(Color(0xFFE79858),Color(0xFFDF7966),Color(0xFF80A88B))
                    repeat(9) { n ->
                        val pos = androidx.compose.ui.geometry.Offset((3+n*37%106)*size.width/110f, (8+n*19%85)*size.height/100f)
                        drawLine(colors[n%3],pos,pos+androidx.compose.ui.geometry.Offset(6f,12f),2.dp.toPx())
                    }
                }
                Image(painterResource(row.sticker()),null, Modifier.size(89.dp).rotate(6f))
            }
        }
    } else {
        val top = if (i == 1) 22.dp else 0.dp
        val bottom = if (i == last) 22.dp else 0.dp
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top,top,bottom,bottom)).background(Paper)
            .clickable(onClick=click).padding(horizontal=14.dp)) {
            if (i > 1) HorizontalDivider(color = Line)
            Row(Modifier.heightIn(min=80.dp),verticalAlignment = Alignment.CenterVertically) {
                val tint = if (row.sticker() in listOf(R.drawable.record_flower,R.drawable.record_house,R.drawable.record_ticket))
                    Blush else MaterialTheme.colorScheme.tertiaryContainer
                Image(painterResource(if (row.optString("kind") == "birthday") R.drawable.record_gift else row.sticker()),
                    null, Modifier.size(44.dp).background(tint,ControlShape).padding(5.dp))
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(title,fontSize = 15.sp,fontWeight = FontWeight.SemiBold, maxLines = 2,overflow=TextOverflow.Ellipsis)
                    Text(next.monthDayLabel()+" · "+if (row.optString("kind") == "birthday") "生日" else "纪念日",
                        style = MaterialTheme.typography.labelMedium,color=Muted)
                }
                Text(if(count==0L)"今天" else "$count", fontWeight = FontWeight.SemiBold, color=Rose,fontSize=18.sp)
                if(count!=0L) Text(" 天后",color=Rose,fontSize=13.sp)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint=Muted)
            }
        }
    }
}

@Composable
internal fun EventSheet(repo: CoupleRepository, data: ScreenData, row: JSONObject, today: LocalDate,
                        close: () -> Unit, edit: () -> Unit, delete: () -> Unit, open: (LocalDate) -> Unit) {
    val start = LocalDate.parse(row.getString("day"))
    val count = daysUntil(row.nextDate(today),today)
    val albums = data.items("album")
    val entries = data.items("journals")
    val photos = remember(albums) { albums.groupBy { it.albumTime()?.toLocalDate() } }
    val journals = remember(entries) { entries.groupBy { it.journalDate() } }
    val memories = (photos.keys+journals.keys).filterNotNull().filter {
        it >= start && it.month == start.month && it.dayOfMonth == start.dayOfMonth
    }.sortedDescending()
    PanelSheet("特别日",close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(PageMargin),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Image(painterResource(row.sticker()), null, Modifier.size(78.dp))
            Text(row.getString("title"), style = MaterialTheme.typography.titleLarge)
            Text(start.longRecordDate()+" · "+if (row.optString("kind")=="birthday") "生日" else "纪念日", color=Muted)
            Text(if (count == 0L) "今天" else "还有 $count 天",style = MaterialTheme.typography.headlineSmall, color=Rose)
            if (memories.isNotEmpty()) Text("这一天的回忆",Modifier.fillMaxWidth().padding(top=12.dp),fontWeight=FontWeight.SemiBold)
            for (date in memories) Row(Modifier.fillMaxWidth().clickable { open(date) }.padding(vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                val list = photos[date].orEmpty()
                if (list.isNotEmpty()) AlbumTile(repo,data,list.first(),Modifier.size(48.dp).clip(ControlShape),plain=true)
                else Icon(Icons.Outlined.Edit,null,Modifier.size(36.dp))
                Text(date.longRecordDate(),Modifier.weight(1f))
                Text(listOfNotNull(list.size.takeIf { it>0 }?.let { "$it 项" },
                    journals[date]?.let { "${it.size} 篇日记" }).joinToString(" · "),color=Muted,fontSize=12.sp)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)
            }
            Row(Modifier.fillMaxWidth().padding(top=10.dp)) {
                TextButton(delete,Modifier.weight(1f)) { Text("删除", color = Terracotta) }
                FilledTonalButton(edit,Modifier.weight(1.8f)) { Text("编辑") }
            }
        }
    }
}

@Composable
internal fun LinkedRecordsSheet(repo: CoupleRepository, data: ScreenData, date: LocalDate, close: () -> Unit,
                                view: (AlbumSelection) -> Unit, read: (String) -> Unit, write: () -> Unit, locate: () -> Unit) {
    val photos = data.items("album").filter { it.albumTime()?.toLocalDate() == date }.sortedByDescending { it.albumTime() }
    val entries = data.items("journals").filter { it.journalDate()==date }
    PanelSheet(date.longRecordDate(),close) {
        LazyColumn(Modifier.fillMaxWidth(),contentPadding=PaddingValues(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            items(entries, key={ it.id }) { entry ->
                Row(Modifier.fillMaxWidth().clickable { read(entry.id) }.padding(vertical=9.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    GardenAvatar(entry.optString("owner")==data.session?.id,Modifier.size(34.dp))
                    Text(entry.optString("body").ifBlank { "图文日记" },Modifier.weight(1f),
                        maxLines=2,overflow=TextOverflow.Ellipsis,style=LetterStyle)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)
                }
            }
            if (entries.isEmpty()) item { TextButton(write) { Text("写日记") } }
            if (photos.isNotEmpty()) item { FilledTonalButton(locate,Modifier.fillMaxWidth()) { Text("在图库中查看 · ${photos.size} 项") } }
            items(photos.chunked(3)) { group ->
                MediaRow(repo,data,group,null,{}, { row -> view(AlbumSelection(row.id,photos.map { it.id })) })
            }
        }
    }
}
