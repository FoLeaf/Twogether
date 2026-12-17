package app.couplespace.twogether

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal enum class Gender(val value: String, val label: String) {
    FEMALE("female", "女生"), MALE("male", "男生")
}

internal enum class PeriodMode { COMPLETE, CARE }

@Composable
internal fun GenderScreen(repo: CoupleRepository, back: () -> Unit) {
    var selection by rememberSaveable { mutableStateOf<Gender?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val close: () -> Unit = { if (!busy) back() }
    val form: @Composable ColumnScope.() -> Unit = {
        Column(
            Modifier.align(Alignment.CenterHorizontally).widthIn(max = 440.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(PageMargin),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ToolCard(Modifier.selectableGroup()) {
                Gender.entries.forEach { gender ->
                    val selected = selection == gender
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected, enabled = !busy, role = Role.RadioButton) {
                                selection = gender
                                error = null
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected, onClick = null, enabled = !busy)
                        Text(gender.label)
                    }
                }
            }
            error?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Terracotta)
            }
            PrimaryButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = selection != null,
                working = busy,
                onClick = {
                    val chosen = selection
                    if (chosen != null && !busy) {
                        busy = true
                        scope.launch {
                            try {
                                error = attempt("性别未能保存，请重试") { repo.setGender(chosen) }
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
            ) { Text("继续") }
        }
    }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize()) {
        Header("选择性别", back = close)
        form()
    }
}
