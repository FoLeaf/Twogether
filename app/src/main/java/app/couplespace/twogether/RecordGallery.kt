package app.couplespace.twogether

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.LocalDate

private val mediaTypes = listOf("全部", "照片", "视频", "实况")

internal data class GalleryFilter(val type: Int = 0, val author: Int = 0, val upload: Boolean = false,
                                  val ascending: Boolean = false, val year: Int? = null,
                                  val offline: Boolean = false) : java.io.Serializable {
    fun time(row: JSONObject) = if (upload) recordCreatedAt(row.optString("created")) else row.albumTime()
    fun date(row: JSONObject) = time(row)?.toLocalDate()
    private fun matches(repo: CoupleRepository, row: JSONObject, owner: String?) =
        (type == 0 || type == when { row.video -> 2; row.motionVideo != null -> 3; else -> 1 }) &&
        (author == 0 || (row.optString("owner") == owner) == (author == 1)) &&
        (!offline || repo.isOffline(row))

    fun count(repo: CoupleRepository, data: ScreenData) = data.items("album").count {
        matches(repo,it,data.session?.id) && (year == null || date(it)?.year == year)
    }

    fun grouped(repo: CoupleRepository, data: ScreenData): Map<LocalDate?, List<JSONObject>> {
        // Compute timestamps once per item, never inside the sort comparator.
        val rows = data.items("album").mapNotNull { row ->
            if (!matches(repo,row,data.session?.id)) return@mapNotNull null
            val stamp = time(row)
            if (year != null && stamp?.year != year) null else stamp to row
        }
        val order = compareByDescending<Pair<java.time.LocalDateTime?,JSONObject>> { it.first }
            .thenByDescending { it.second.optString("created") }.thenBy { it.second.id }
        return rows.sortedWith(if(ascending) order.reversed() else order)
            .groupBy({ it.first?.toLocalDate() }, { it.second })
    }

}

@Composable
internal fun FilterSheet(repo: CoupleRepository, data: ScreenData, filter: GalleryFilter,
                         close: () -> Unit, apply: (GalleryFilter) -> Unit) {
    var next by remember { mutableStateOf(filter) }
    val years = remember(data.items("album"),next.upload) {
        data.items("album").mapNotNull { next.date(it)?.year }.distinct().sortedDescending()
    }
    val count = remember(next,data.items("album")) { next.count(repo,data) }
    PanelSheet("筛选与排序", close) {
        Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()).padding(horizontal=PageMargin),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("媒体类型")
            Segments(mediaTypes.indices.toList(), next.type, { next=next.copy(type=it) }) { mediaTypes[it] }
            Text("排序依据")
            Segments(listOf(false,true), next.upload, { next=next.copy(upload=it,year=null) }) { if(it)"上传时间" else "拍摄时间" }
            Text("排列顺序")
            Segments(listOf(false,true),next.ascending,{ next=next.copy(ascending=it) }) { if(it)"最早在前" else "最新在前" }
            Text("上传者")
            Segments(listOf(0,1,2),next.author,{ next=next.copy(author=it) }) { listOf("两个人","我","伴侣")[it] }
            if (years.isNotEmpty()) {
                Text(if(next.upload)"上传年份" else "拍摄年份")
                AlbumOptions(listOf("全部")+years.map(Int::toString),years.indexOf(next.year)+1) {
                    next=next.copy(year=years.getOrNull(it-1))
                }
            }
            Text("保存状态")
            Segments(listOf(false,true),next.offline,{ next=next.copy(offline=it) }) { if(it)"已离线保存" else "全部" }
        }
        Row(Modifier.fillMaxWidth().padding(PageMargin),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ next=GalleryFilter() },Modifier.weight(1f).heightIn(min=48.dp)) { Text("重置") }
            PrimaryButton(onClick={apply(next)},modifier=Modifier.weight(2f)) { Text("查看 $count 项") }
        }
    }
}

@Composable
internal fun MediaRow(repo: CoupleRepository, data: ScreenData, group: List<JSONObject>, chosen: Set<String>?,
                      hold: (JSONObject) -> Unit, tap: (JSONObject) -> Unit) {
    val favorite = data.favoriteBook()
    val liked = remember(favorite) { favorite?.bookIds()?.toSet().orEmpty() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(3) { i ->
            val tile = Modifier.weight(1f).aspectRatio(1f)
            val row = group.getOrNull(i)
            if (row == null) Spacer(tile)
            else {
                val checked = chosen?.contains(row.id) == true
                val shape = RoundedCornerShape(7.dp)
                Box(tile.clip(shape).combinedClickable(onClick = { tap(row) },
                    onLongClick = { if (chosen == null) hold(row) else tap(row) })) {
                    AlbumTile(repo,data,row,Modifier.matchParentSize())
                    if (chosen != null) {
                        if (checked) Box(Modifier.matchParentSize().border(3.dp,Rose,shape))
                        Checkbox(checked,null,Modifier.align(Alignment.TopEnd).padding(5.dp).background(Paper,CircleShape))
                    } else if (row.id in liked) {
                        Icon(Icons.Default.Favorite,"已喜欢",Modifier.align(Alignment.BottomStart).padding(6.dp)
                            .size(19.dp).background(Color.Black.copy(.21f),CircleShape).padding(2.dp),tint=Color.White)
                    }
                }
            }
        }
    }
}

@Composable
internal fun Gallery(repo: CoupleRepository, data: ScreenData, state: LazyListState, modifier: Modifier, activePage: Boolean,
                     groups: Map<LocalDate?,List<JSONObject>>, entries: Map<LocalDate?,List<JSONObject>>,
                     filter: GalleryFilter, apply: (GalleryFilter) -> Unit, picking: (Boolean) -> Unit,
                     open: (AlbumSelection) -> Unit, day: (LocalDate) -> Unit, changed: () -> Unit, pending: @Composable () -> Unit) {
    val chunks = remember(groups) { groups.mapValues { (_, rows) -> rows.chunked(3) } }
    val visible = remember(groups) { groups.values.flatten() }
    val ids = remember(visible) { visible.map { it.id } }
    var chosen by remember { mutableStateOf<Set<String>?>(null) }
    fun exit() { chosen=null; changed() }
    fun toggle(row: JSONObject) {
        val set = chosen.orEmpty()
        chosen = if(row.id in set) set-row.id else set+row.id
    }
    LaunchedEffect(chosen != null) { picking(chosen != null) }
    BackHandler(activePage && chosen!=null) { exit() }
    LaunchedEffect(activePage) { if (!activePage) chosen=null }
    Column(modifier) {
        if (chosen == null) {
            if (filter.copy(type=0) != GalleryFilter() && visible.isNotEmpty()) {
                val tags = listOfNotNull(if (filter.author==1) "我上传" else if(filter.author==2)"伴侣上传" else null,
                    filter.year?.let { "${it}年" }, if(filter.offline)"已离线" else null,
                    if(filter.upload || filter.ascending) (if(filter.upload)"上传时间" else "拍摄时间")+
                        (if(filter.ascending)" ↑" else " ↓") else null)
                TextButton({apply(GalleryFilter())},Modifier.padding(horizontal=12.dp)) {
                    Text(tags.joinToString(" · ")+"　${visible.size} 项")
                    Icon(Icons.Default.Close,"清除筛选")
                }
            }
        } else {
            BatchBar(repo,data,visible,chosen.orEmpty(),{ chosen=it },::exit)
        }
        LazyColumn(Modifier.weight(1f),state=state,contentPadding=PaddingValues(start=8.dp,end=8.dp,bottom=LocalBottomClearance.current + 16.dp),
            verticalArrangement=Arrangement.spacedBy(3.dp)) {
            item("tasks") { pending() }
            if(visible.isEmpty()) item {
                if(data.items("album").isEmpty()) Text("还没有照片或视频",Modifier.fillMaxWidth().padding(28.dp),textAlign=TextAlign.Center,color=Muted)
                else RecordEmpty("没有符合条件的照片或视频","清除筛选") { apply(GalleryFilter()) }
            }
            for ((date, rows) in groups) {
                item("day:$date") {
                    Row(Modifier.fillMaxWidth().padding(horizontal=9.dp).heightIn(min=46.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text(recordDateLabel(date),fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                        if(date!=null) {
                            Text("  "+date.weekName(),color=Muted,fontSize=13.sp)
                            if(!filter.upload && entries.containsKey(date) && chosen==null) IconButton({day(date)}) {
                                Icon(painterResource(R.drawable.record_book),"查看当天日记",Modifier.size(17.dp),tint=Rose)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        if(chosen!=null) {
                            val all = rows.all { it.id in chosen.orEmpty() }
                            TextButton({ val batch=rows.map { it.id }.toSet()
                                chosen = if(all) chosen.orEmpty()-batch else chosen.orEmpty()+batch
                            }) { Text(if(all)"取消当天" else "选择当天") }
                        } else if(date==groups.keys.first()) TextButton({chosen=emptySet()}) {
                            Icon(Icons.Default.CheckCircle,null, Modifier.size(16.dp))
                            Text(" 选择")
                        } else Text("${rows.size} 项",color=Muted,fontSize=13.sp)
                    }
                }
                items(chunks.getValue(date), key={ it.first().id }, contentType={ "galleryRow" }) { group ->
                    MediaRow(repo,data,group,chosen,::toggle) { row ->
                        if(chosen!=null) toggle(row) else open(AlbumSelection(row.id,ids))
                    }
                }
            }
        }
    }
}

@Composable
internal fun RowScope.GalleryTools(filter: GalleryFilter, progress: Float,
                                    apply: (GalleryFilter) -> Unit, filters: () -> Unit) {
    mediaTypes.forEachIndexed { i, label ->
        val active = i == filter.type
        Box(Modifier.weight(1f).height(48.dp).clip(CircleShape)
            .selectable(active,role=Role.Tab) { apply(filter.copy(type=i)) },
            contentAlignment=Alignment.Center) {
            Text(label,Modifier.background(if(active) Rose else Color.Transparent,CircleShape)
                .padding(horizontal=12.dp - 8.dp*progress,vertical=6.dp),
                color=if(active) MaterialTheme.colorScheme.onPrimary else Muted,
                fontSize=(14f - progress).sp,maxLines=1,fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal)
        }
    }
    if (progress < 1f) Spacer(Modifier.weight(.5f*(1f-progress)))
    IconButton(filters) {
        Icon(painterResource(R.drawable.record_filter),"筛选与排序",Modifier.size(21.dp),tint=Ink)
    }
}
