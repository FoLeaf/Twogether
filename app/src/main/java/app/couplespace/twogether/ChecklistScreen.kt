package app.couplespace.twogether

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject

private enum class ChecklistTab(val label: String) { TODO("待完成"), DONE("已完成"), MEMORIES("回忆") }

@Composable
internal fun ChecklistScreen(repo: CoupleRepository, data: ScreenData) {
    val rows = data.items("checklist")
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var title by rememberSaveable { mutableStateOf("") }
    var draftId by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var completing by rememberSaveable { mutableStateOf<String?>(null) }
    var undo by rememberSaveable { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableStateOf(ChecklistTab.TODO) }
    var browsing by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val sorted = remember(rows) {
        rows.sortedWith(compareBy<JSONObject> { it.optBoolean("completed") }.thenBy { it.cursor })
    }

    fun submit(failure: String, work: suspend () -> Unit) {
        pending = true
        error = null
        scope.launch {
            try { error = attempt(failure, work) }
            finally { pending = false }
        }
    }

    fun edit(row: JSONObject?) {
        error = null
        title = row?.optString("title").orEmpty()
        draftId = newId()
        editing = row?.id ?: ""
    }

    LazyColumn(contentPadding = PaddingValues(PageMargin, 8.dp, PageMargin, 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "checklist-actions") {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SecondaryButton(enabled = !pending, onClick = { error = null; browsing = true }) { Text("找灵感") }
                PrimaryButton(enabled = !pending, onClick = { edit(null) }) { Text("添一件小事") }
            }
        }
        item(key = "checklist-progress") {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val done = rows.count { it.optBoolean("completed") }
                Text("一起做过", style = LetterStyle)
                Text("$done/${rows.size}", style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { contentDescription = "已完成 $done 项，共 ${rows.size} 项" })
                val progress = gardenProgress(if (rows.isEmpty()) 0f else done.toFloat() / rows.size)
                LinearProgressIndicator(progress = { progress.value },
                    modifier = Modifier.fillMaxWidth().height(8.dp), color = Rose, trackColor = Blush)
            }
            UnderlineTabs(ChecklistTab.entries, tab, { tab = it }) { it.label }
            if (editing == null && deleting == null && !browsing) error?.let { Text(it, color = Terracotta) }
        }
            if (tab == ChecklistTab.MEMORIES) {
                val memories = keptChecklistCompletions(rows)
                if (memories.isEmpty()) item { Text("还没有收藏的回忆", color = Muted) }
                items(memories, key = { it.id }) { row ->
                    CompletionMemory(repo, data, row) { completing = row.id }
                }
            } else {
                val visible = sorted.filter { it.optBoolean("completed") == (tab == ChecklistTab.DONE) }
                if (visible.isEmpty()) item { Text(if (tab == ChecklistTab.DONE) "还没有完成的小事" else "想一起做点什么？", style = LetterStyle) }
                items(visible, key = { it.id }) { row ->
                    val name = row.getString("title")
                    val done = row.optBoolean("completed")
                    Surface(modifier = Modifier.animateItem(), shape = Panel, color = Paper) {
                        Column {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(done, {
                                    if (it) completing = row.id else undo = row.id
                                }, enabled = !pending, modifier = Modifier.semantics { contentDescription = name })
                                Text(name, Modifier.weight(1f), color = if (done) Muted else Ink)
                                IconButton(enabled = !pending, onClick = { edit(row) }) { Icon(Icons.Outlined.Edit, "编辑 $name") }
                                IconButton(enabled = !pending, onClick = { error = null; deleting = row.id }) {
                                    Icon(Icons.Outlined.Delete, "删除 $name")
                                }
                            }
                            if (done) TextButton(enabled = !pending, onClick = { completing = row.id },
                                modifier = Modifier.padding(start = 12.dp)) { Text("完成记录") }
                        }
                    }
                }
            }
    }
    completing?.let { id ->
        rows.firstOrNull { it.id == id }?.let { CompletionEditor(repo, data, it) { completing = null } }
    }
    undo?.let { id ->
        ConfirmDialog("删除完成记录？", working = pending, onDismiss = { undo = null }, error = error) {
            submit("完成记录未能删除，请重试") {
                repo.save("checklist", json("completed" to false), id)
                undo = null
            }
        }
    }

    if (browsing) {
        var category by rememberSaveable { mutableStateOf(TemplateCategory.EVERYDAY) }
        val close = { if (!pending) { browsing = false; error = null } }
        val added = rows.mapTo(HashSet()) { it.optString("template") }
        PanelSheet("找灵感", close, dismissEnabled = !pending) {
                UnderlineTabs(TemplateCategory.entries, category, { category = it }, Modifier.padding(horizontal = PageMargin)) { it.label }
                error?.let { Text(it, Modifier.padding(horizontal = PageMargin), color = Terracotta) }
                LazyColumn(contentPadding = PaddingValues(PageMargin, 8.dp, PageMargin, 24.dp)) {
                    checklistTemplates.filter { it.category == category }.forEach { theme ->
                        item(key = theme.name) {
                            Text(theme.name, Modifier.padding(top = 12.dp, bottom = 4.dp),
                                color = Muted, style = MaterialTheme.typography.titleMedium)
                        }
                        items(theme.items, key = { it.id }) { template ->
                            val present = template.id in added
                            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ToolIcon(if (category == TemplateCategory.OCCASIONS) CalendarIcon else CoupleIcon)
                                Text(template.title, Modifier.weight(1f))
                                if (present) {
                                    Text("已加入", Modifier.padding(horizontal = 8.dp), color = Muted)
                                    Icon(Icons.Default.Check, null, tint = SelectedInk)
                                } else {
                                    SecondaryButton(enabled = !pending, onClick = {
                                        submit("未能加入清单，请重试") {
                                            repo.save("checklist", json("title" to template.title, "template" to template.id))
                                        }
                                    }, modifier = Modifier.semantics { contentDescription = "加入 ${template.title}" }) { Text("加入") }
                                }
                            }
                            HorizontalDivider(color = Line)
                        }
                    }
                }
        }
    }
    editing?.let { id ->
        val create = id.isEmpty()
        EditorSheet(if (create) "新建小事" else "编辑小事", pending, title.isNotBlank(),
            close = { editing = null; error = null }, saveLabel = if (create) "加入清单" else "保存", save = {
                submit("保存失败，请重试") {
                    repo.save("checklist", json("title" to title.trim()), id.ifEmpty { null }, draftId = draftId)
                    if (create) tab = ChecklistTab.TODO
                    editing = null
                }
            }) {
            OutlinedTextField(title, { title = it; error = null }, Modifier.fillMaxWidth(), enabled = !pending, singleLine = true,
                label = { Text("名称") }, shape = ControlShape, isError = error != null,
                supportingText = error?.let { { Text(it) } }, colors = fieldColors())
        }
    }
    deleting?.let { id ->
        val name = rows.firstOrNull { it.id == id }?.optString("title").orEmpty()
        ConfirmDialog(if (name.isEmpty()) "删除事项？" else "删除「$name」？", working = pending, error = error,
            onDismiss = { if (!pending) { deleting = null; error = null } }) {
            submit("删除失败，请重试") { repo.remove("checklist", id); deleting = null }
        }
    }
}
