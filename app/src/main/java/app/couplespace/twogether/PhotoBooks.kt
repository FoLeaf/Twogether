package app.couplespace.twogether

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private const val BOOKS = "photo_books"
internal fun ScreenData.favoriteBook() = items(BOOKS).firstOrNull {
    it.optBoolean("favorite") && it.optString("owner") == session?.id
}
internal fun JSONObject.bookIds() = legacyNames("photos")
private fun ScreenData.books() = items(BOOKS).asReversed().filterNot { it.optBoolean("favorite") }

private suspend fun changeLikes(repo: CoupleRepository, rows: List<String>, remove: Boolean = false) {
    val book = repo.state.value.favoriteBook()
    if (book != null) {
        val current = book.bookIds().toSet()
        val changes = rows.filter { (it in current) == remove }
        if (changes.isNotEmpty()) repo.save(BOOKS, json((if (remove) "photos-" else "photos+") to JSONArray(changes)), book.id)
    }
    else if (!remove) repo.save(BOOKS,json("name" to "喜欢","favorite" to true,"photos" to JSONArray(rows)))
}

@Composable
internal fun PhotoBooks(repo: CoupleRepository, data: ScreenData, state: LazyListState, modifier: Modifier,
                        listing: Boolean, open: (String) -> Unit, view: (AlbumSelection) -> Unit, create: () -> Unit) {
    val books = data.books()
    val album = data.items("album")
    val media = remember(album) { album.associateBy { it.id } }
    val years = remember(album) { album.filterNot { it.video }.mapNotNull { photo ->
        photo.albumTime()?.let { it to photo }
    }.sortedByDescending { it.first }.groupBy({ it.first.year },{ it.second }) }
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    val year = selected?.takeIf { it in years } ?: years.keys.firstOrNull()
    val review = years[year].orEmpty()
    var menu by remember { mutableStateOf(false) }
    val likes = data.favoriteBook()?.bookIds().orEmpty().mapNotNull(media::get)
    val videos = remember(album) { album.filter { it.video } }
    val offline = remember(album, data.mediaVersion) { album.filter(repo::isOffline) }
    LazyColumn(modifier,state = state,contentPadding=PaddingValues(17.dp,14.dp,17.dp,LocalBottomClearance.current+14.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        item {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("我的相簿",fontWeight=FontWeight.Bold,fontSize=18.sp)
                Text("  ${books.size}",color=Muted,fontSize=13.sp)
            }
        }
        if (books.isEmpty()) item { RecordEmpty("还没有相簿","新建相簿",create) }
        items(books.chunked(if(listing) 1 else 2),key={ it.first().id }) { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                for (b in pair) {
                    val photos = b.bookIds().mapNotNull(media::get)
                    val title = b.optString("name")
                    val cell = Modifier.weight(1f).clip(ControlShape).clickable { open(b.id) }
                    if (listing) Row(cell,verticalAlignment=Alignment.CenterVertically) {
                        BookCover(repo,data,photos.firstOrNull(),Modifier.size(76.dp).clip(ControlShape))
                        Column(Modifier.weight(1f).padding(start=13.dp)) {
                            Text(title,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
                            Text("${photos.size} 项",color=Muted,fontSize=13.sp)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,tint=Muted)
                    } else Column(cell.padding(top=9.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth(.87f).aspectRatio(1f),contentAlignment=Alignment.Center) {
                            for (i in 1 downTo 0) Surface(Modifier.matchParentSize().rotate(if(i==0)4f else -6f),
                                color=if(LocalNight.current) Color(0xFF363854) else Color.White,
                                shape=RoundedCornerShape(7.dp),shadowElevation=3.dp) {
                                BookCover(repo,data,photos.getOrNull(i) ?: photos.firstOrNull(),Modifier.fillMaxSize()
                                    .padding(start=6.dp,end=6.dp,top=6.dp,bottom=13.dp).clip(RoundedCornerShape(3.dp)))
                            }
                            Box(Modifier.align(Alignment.TopCenter).offset(y=(-5).dp).rotate(-7f).fillMaxWidth(.42f)
                                .height(13.dp).background(Color(0xCFEBD897)))
                        }
                        Text(title,Modifier.padding(top=13.dp),fontSize=15.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text("${photos.size} 项",color=Muted,fontSize=13.sp)
                    }
                }
                if (!listing && pair.size==1) Spacer(Modifier.weight(1f))
            }
        }
        if (review.isNotEmpty()) item {
            val play = { view(AlbumSelection(review.first().id, review.map { it.id }, play=true)) }
            Box(Modifier.fillMaxWidth().aspectRatio(1.95f).clip(Panel).clickable(onClick=play)) {
                AlbumTile(repo,data,review.first(),Modifier.matchParentSize(),plain=true)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.72f)))))
                Row(Modifier.align(Alignment.BottomStart).padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TextButton({ if(years.size>1) menu=true else play() }) {
                            Text("$year 年度回顾",color=Color.White,fontSize=21.sp,fontWeight=FontWeight.Bold)
                            if(years.size>1) Icon(Icons.Default.KeyboardArrowDown,"选择年份",tint=Color.White)
                        }
                        DropdownMenu(menu,{menu=false}) {
                            for (y in years.keys) DropdownMenuItem(text={ Text("${y}年") },onClick={ selected=y; menu=false })
                        }
                    }
                    IconButton(play,Modifier.background(Color.White,CircleShape)) { Icon(Icons.Default.PlayArrow,"播放年度回顾",tint=Color.Black) }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                for ((title,rows) in listOf("喜欢" to likes,"视频" to videos,"已离线" to offline)) {
                    Column(Modifier.weight(1f).clip(ControlShape).clickable { open(title) }) {
                        BookCover(repo,data,rows.firstOrNull(),Modifier.fillMaxWidth().aspectRatio(1.2f).clip(ControlShape))
                        Text("$title  ${rows.size}",Modifier.padding(top=5.dp),fontSize=14.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun BookCover(repo: CoupleRepository,data: ScreenData,row: JSONObject?,modifier: Modifier) {
    if(row==null) Box(modifier.background(Blush),contentAlignment=Alignment.Center) { Icon(PictureIcon,null,tint=SelectedInk) }
    else AlbumTile(repo,data,row,modifier,plain=true)
}

@Composable
internal fun BookDetail(repo: CoupleRepository,data: ScreenData,id: String,view: (AlbumSelection)->Unit,
                        picker: AlbumMediaPicker,close: ()->Unit) {
    val book = data.books().find { it.id==id }
    val album = data.items("album")
    val byId = remember(album) { album.associateBy { it.id } }
    val rows = remember(book,album,id,data.favoriteBook(),data.mediaVersion) { when(id) {
        "喜欢" -> data.favoriteBook()?.bookIds().orEmpty().mapNotNull(byId::get)
        "视频" -> album.filter { it.video }.asReversed()
        "已离线" -> album.filter(repo::isOffline).asReversed()
        else -> book?.bookIds()?.mapNotNull(byId::get)
    } }
    if(rows==null) { LaunchedEffect(id) { close() };return }
    var chosen by remember { mutableStateOf<Set<String>?>(null) }
    var adding by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope=rememberCoroutineScope()
    val tasks by repo.albumTasks.status.collectAsState()
    val canUpload = !picker.importing && picker.compressionUri == null && picker.items.isEmpty() &&
        (tasks.count == 0 || tasks.done == tasks.count)
    fun toggle(row: JSONObject) {
        val set=chosen.orEmpty()
        chosen=if(row.id in set)set-row.id else set+row.id
    }
    val ids = rows.map { it.id }
    fun leave() { if(chosen!=null)chosen=null else close() }
    FullPage(::leave) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(systemInsets)) {
            Header(book?.optString("name")?.let { if(it.length>12)it.take(11)+"…" else it } ?: id,back=::leave) {
                if(book!=null) {
                    IconButton({ adding=true }) { Icon(Icons.Default.Add,"添加到相簿") }
                    if(book.optString("owner")==data.session?.id) {
                        IconButton({ rename=true }) { Icon(Icons.Outlined.Edit,"相簿改名") }
                        IconButton({ error=null;delete=true }) { Icon(Icons.Outlined.Delete,"删除相簿") }
                    }
                }
            }
            if(chosen!=null) BatchBar(repo,data,rows,chosen.orEmpty(),{chosen=it},{chosen=null},book)
            else Row(Modifier.fillMaxWidth().padding(horizontal=PageMargin),verticalAlignment=Alignment.CenterVertically) {
                Text("${rows.size} 项",Modifier.weight(1f),color=Muted)
                if(rows.isNotEmpty()) TextButton({chosen=emptySet()}) { Text("选择") }
            }
            if(rows.isEmpty()) Text("暂无内容",Modifier.fillMaxWidth().padding(32.dp),textAlign=TextAlign.Center,color=Muted)
            AlbumTaskBar(repo,tasks)
            picker.error?.let { Text(it,Modifier.padding(horizontal=PageMargin),color=Terracotta) }
            LazyColumn(contentPadding=PaddingValues(horizontal=8.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                if (rows.isNotEmpty() && chosen==null) item("cover") {
                    Box(Modifier.fillMaxWidth().padding(horizontal=8.dp).padding(bottom=10.dp)
                        .aspectRatio(1.9f).clip(Panel)) {
                        AlbumTile(repo,data,rows.first(),Modifier.matchParentSize(),plain=true) {
                            view(AlbumSelection(rows.first().id,ids))
                        }
                    }
                }
                items(rows.chunked(3),key={it.first().id}) { group ->
                    MediaRow(repo,data,group,chosen,::toggle) { row ->
                        if(chosen!=null)toggle(row) else view(AlbumSelection(row.id,ids))
                    }
                }
            }
        }
    }
    if(book!=null && adding) PanelSheet("添加到相簿",close={adding=false}) {
        Column(Modifier.padding(horizontal=PageMargin)) {
            SecondaryButton(onClick={ adding=false;picker.pick(book) },modifier=Modifier.fillMaxWidth(),enabled=canUpload) { Text("上传照片") }
            TextButton(onClick={ adding=false;choosing=true },modifier=Modifier.fillMaxWidth()) { Text("从图库选择") }
        }
    }
    if(book!=null && choosing) {
        val existing = ids.toSet()
        PickAlbumMedia(repo,data,album.filterNot { it.id in existing },close={choosing=false}) { more ->
            repo.save(BOOKS,json("photos+" to JSONArray(more)),book.id)
            choosing=false
        }
    }
    if(book!=null && rename) BookEditor(repo,data,book=book,close={rename=false})
    if(book!=null && delete) ConfirmDialog("删除相簿「${book.optString("name")}」？图库照片将保留。",
        onDismiss={if(!working)delete=false},working=working,error=error) {
        working=true
        scope.launch {
            try { error=attempt("删除相簿失败") { repo.remove(BOOKS,id);close() } }
            finally { working=false }
        }
    }
}

@Composable
internal fun PickAlbumMedia(repo: CoupleRepository, data: ScreenData, rows: List<JSONObject>, limit: Int = Int.MAX_VALUE,
                            close: () -> Unit, save: suspend (List<String>) -> Unit) {
    MediaPicker(repo,data,"选择照片或视频",rows,limit,close=close,save=save)
}

@Composable
private fun MediaPicker(repo: CoupleRepository,data: ScreenData,title: String,rows: List<JSONObject>,limit: Int,
                        valid: Boolean=true, requireSelection: Boolean=true, label: String="加入",
                        header: @Composable ()->Unit = {},close: ()->Unit,save: suspend (List<String>)->Unit) {
    val sorted = remember(rows) { rows.sortedByDescending { it.albumTime() } }
    var picked by rememberSaveable { mutableStateOf<List<String>>(arrayListOf()) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope=rememberCoroutineScope()
    val set=picked.toSet()
    fun toggle(row: JSONObject) {
        if(working)return
        if(row.id in set)picked=ArrayList(picked-row.id)
        else if(picked.size<limit)picked=ArrayList(picked+row.id)
        else error="最多再选 $limit 项"
    }
    PanelSheet(title,close,dismissEnabled=!working) {
        LazyColumn(Modifier.weight(1f,fill=false).fillMaxWidth(),
            contentPadding=PaddingValues(horizontal=14.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            item { header() }
            if (sorted.isEmpty() && requireSelection) item { Text("没有更多可选内容",Modifier.padding(vertical=20.dp),color=Muted) }
            items(sorted.chunked(3),key={it.first().id}) { group -> MediaRow(repo,data,group,set,::toggle,::toggle) }
        }
        error?.let { Text(it,Modifier.padding(horizontal=PageMargin),color=Terracotta) }
        PrimaryButton(onClick={
            working=true
            scope.launch {
                try { error=attempt("保存失败，请重试") { save(picked) } }
                finally { working=false }
            }
        },modifier=Modifier.fillMaxWidth().imePadding().padding(PageMargin),enabled=valid&&(!requireSelection||picked.isNotEmpty()),working=working) {
            Text(if(requireSelection)"$label · ${picked.size} 项" else label)
        }
    }
}

@Composable
internal fun BookEditor(repo: CoupleRepository,data: ScreenData,book: JSONObject?=null,
                        initial: List<String> = emptyList(), close: ()->Unit, onCreated: ()->Unit = close) {
    var name by rememberSaveable { mutableStateOf(book?.optString("name").orEmpty()) }
    val duplicate=data.books().any { it.id!=book?.id && it.optString("name")==name.trim() }
    val pick = book==null && initial.isEmpty()
    MediaPicker(repo,data,if(book==null)"新建相簿" else "相簿改名",if(pick)data.items("album") else emptyList(),
        10000,valid=name.isNotBlank()&&!duplicate,requireSelection=pick,label=if(book==null)"创建" else "保存",header={
            OutlinedTextField(name,{ if(it.length<=80) name=it },Modifier.fillMaxWidth().padding(bottom=10.dp),
                label={Text("相簿名称")},shape=ControlShape,singleLine=true,isError=duplicate,
                supportingText=if(duplicate){{Text("已有同名相簿")}}else null)
            if(initial.isNotEmpty()) Text("已选 ${initial.size} 项",color=Muted)
        },close=close) { picked ->
        val fields=json("name" to name.trim())
        if(book==null)fields.put("photos",JSONArray(initial.ifEmpty { picked }))
        repo.save(BOOKS,fields,book?.id)
        onCreated()
    }
}

@Composable
internal fun AddToBook(repo: CoupleRepository,data: ScreenData,ids: List<String>,close: ()->Unit,done: ()->Unit) {
    var creating by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope=rememberCoroutineScope()
    if(creating) {
        BookEditor(repo,data,initial=ids,close={creating=false},onCreated=done)
        return
    }
    PanelSheet("加入相簿",close,dismissEnabled=!working) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal=PageMargin)) {
            item { TextButton({creating=true},enabled=!working) { Icon(Icons.Default.Add,null);Text("新建相簿") } }
            if(error!=null)item { Text(error.orEmpty(),color=Terracotta) }
            items(data.books(),key={it.id}) { book ->
                val existing=book.bookIds().toSet()
                val more=ids.filterNot { it in existing }
                Row(Modifier.fillMaxWidth().clickable(enabled=!working&&more.isNotEmpty()) {
                    working=true
                    scope.launch {
                        try { error=attempt("加入失败，请重试") {
                            repo.save(BOOKS,json("photos+" to JSONArray(more)),book.id)
                            done()
                        } } finally { working=false }
                    }
                }.padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
                    BookCover(repo,data,data.items("album").firstOrNull { it.id==book.bookIds().firstOrNull() },
                        Modifier.size(52.dp).clip(ControlShape))
                    Text(book.optString("name"),Modifier.weight(1f).padding(horizontal=10.dp),maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(if(more.isEmpty())"已加入" else "${existing.size} 项",color=Muted)
                }
            }
        }
    }
}

@Composable
internal fun BatchBar(repo: CoupleRepository,data: ScreenData,rows: List<JSONObject>,selected: Set<String>,
                      choose: (Set<String>)->Unit,exit: ()->Unit,book: JSONObject?=null) {
    val chosen=rows.filter { it.id in selected }
    val ids=chosen.map { it.id }
    var add by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    val unlike=ids.isNotEmpty()&&data.favoriteBook()?.bookIds()?.toSet()?.containsAll(ids)==true
    fun runSave(action:suspend ()->Unit) {
        working=true
        scope.launch {
            try { error=attempt("操作失败，请重试") { action();exit() } }
            finally { working=false }
        }
    }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
        TextButton(exit,enabled=!working) { Text("取消 (${ids.size})") }
        TextButton({choose(if(chosen.size==rows.size)emptySet() else rows.map { it.id }.toSet())},enabled=!working) {
            Text(if(chosen.size==rows.size)"取消全选" else "全选")
        }
        TextButton({runSave { changeLikes(repo,ids,unlike) }},enabled=!working&&ids.isNotEmpty()) { Text(if(unlike)"取消喜欢" else "喜欢") }
        TextButton({add=true},enabled=!working&&ids.isNotEmpty()) { Text("加入相簿") }
        IconButton({controls=true},enabled=!working&&ids.isNotEmpty()) { Icon(Icons.Default.MoreVert,"更多批量操作") }
    }
    if(working) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(it,color=Terracotta) }
    if(add)AddToBook(repo,data,ids,{add=false},exit)
    if(controls)PanelSheet("已选择 ${ids.size} 项",{controls=false}) {
        if(book!=null) TextButton({controls=false;runSave {
            repo.save(BOOKS,json("photos-" to JSONArray(ids)),book.id)
        }},Modifier.padding(horizontal=PageMargin)) { Text("从相簿移除") }
        AlbumBatch(repo,chosen,data.session?.id,exit)
    }
}

@Composable
internal fun ViewerLinks(repo: CoupleRepository, data: ScreenData, row: JSONObject, journal: (JSONObject)->Unit,
                         dismiss: ()->Unit) {
    val liked = row.id in data.favoriteBook()?.bookIds().orEmpty()
    val entry = data.items("journals").any { it.journalDate()==row.albumTime()?.toLocalDate() }
    val scope=rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var add by remember { mutableStateOf(false) }
    DropdownMenuItem(text={Text(if(liked)"取消喜欢" else "喜欢")},enabled=!saving,onClick={
        saving=true
        scope.launch {
            try { error=attempt("操作失败，请重试") { changeLikes(repo,listOf(row.id),liked);dismiss() } }
            finally { saving=false }
        }
    })
    DropdownMenuItem(text={Text("加入相簿")},onClick={add=true})
    DropdownMenuItem(text={Text(if(entry)"当天日记" else "写日记")},onClick={dismiss();journal(row)})
    error?.let { Text(it,color=Terracotta) }
    if(add) AddToBook(repo,data,listOf(row.id),{add=false},dismiss)
}


@Composable
internal fun PhotoActions(repo: CoupleRepository, data: ScreenData, row: JSONObject, journal: (JSONObject) -> Unit) {
    val liked = row.id in data.favoriteBook()?.bookIds().orEmpty()
    val day = row.albumTime()?.toLocalDate()
    val hasEntry = data.items("journals").any { it.journalDate()==day }
    var offline by remember(row.id,row.mediaKey) { mutableStateOf(repo.isOffline(row)) }
    var adding by remember(row.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember(row.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun save(action: suspend ()->Unit) {
        saving=true
        scope.launch {
            try { failure=attempt("操作失败，请重试",action) }
            finally { saving=false }
        }
    }
    failure?.let { Text(it,color=Terracotta) }
    if(saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth().padding(vertical=8.dp,horizontal=6.dp)) {
        val labels = listOf(if(liked)"已喜欢" else "喜欢","加入相簿",if(offline)"已离线" else "离线保存",if(hasEntry)"当天日记" else "写日记")
        val icons = listOf(if(liked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,PictureIcon,
            if(offline) Icons.Default.Check else DownloadIcon,Icons.Outlined.Edit)
        for(i in labels.indices) {
            Column(Modifier.weight(1f).clip(ControlShape).clickable(enabled=!saving) {
                when(i) {
                    0 -> save { changeLikes(repo,listOf(row.id),liked) }
                    1 -> adding=true
                    2 -> save {
                        if(offline)repo.unpinAlbum(row) else repo.pinAlbum(row)
                        offline=repo.isOffline(row)
                    }
                    else -> journal(row)
                }
            }.padding(vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Icon(icons[i],null,tint=if(i==0&&liked) Terracotta else Ink)
                Text(labels[i],color=Ink,fontSize=12.sp)
            }
        }
    }
    if(adding) AddToBook(repo,data,listOf(row.id),{adding=false},{adding=false})
}
