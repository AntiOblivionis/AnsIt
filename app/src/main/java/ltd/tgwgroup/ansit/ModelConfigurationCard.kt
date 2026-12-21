package ltd.tgwgroup.ansit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * 模型配置卡片：多供应商、多模型、角色勾选（作答/裁判）、识屏模型指定与云端模型列表。
 * 类型（多模态/纯文本）自动判断并展示标签，不需要用户额外操作。
 */
@Composable
internal fun ModelConfigurationCard(
    state: MainState,
    onPoolEdit: (ModelPoolForm) -> Unit,
    onFetchModels: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val pool = state.pool
    val enabled = !state.saving && !state.searchSaving
    val enabledMultimodal = pool.enabledMultimodalCount()
    val enabledText = pool.enabledTextCount()
    val judges = pool.judgeCount()
    val recognition = pool.effectiveRecognition()
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(20.dp).testTag("model_config_card"),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("模型配置", style = MaterialTheme.typography.titleLarge)
                Text("可添加多个供应商，每个供应商下可添加多个模型。勾选「作答」的模型会并行答题，" +
                    "勾选「裁判」的模型负责汇总判定（少数服从多数）；只勾选一个模型时保持原版单模型行为。" +
                    "纯文本模型看不到屏幕，会由多模态识屏模型先转写截图内容后再作答。",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.poolLoading) {
                Text("正在读取模型配置…", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            pool.providers.forEachIndexed { index, provider ->
                ProviderEditor(provider, pool, enabled, index > 0 || pool.providers.size > 1, onPoolEdit, onFetchModels)
                if (index < pool.providers.lastIndex) HorizontalDivider()
            }
            AddProviderRow(pool, enabled, onPoolEdit)
            RecognitionSelector(pool, enabled, onPoolEdit)
            Text("多模态作答 $enabledMultimodal 个 · 纯文本作答 $enabledText 个 · 裁判 $judges 个",
                style = MaterialTheme.typography.labelMedium,
                color = if (enabledCountError(pool)) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary)
            if (enabledText > 0) {
                Text("有纯文本模型参与作答：每次答题将额外调用 1 次识屏（由 " +
                    (recognition?.let { formatRecognition(pool, it) } ?: "未找到多模态模型") + " 完成）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (enabledMultimodal + enabledText > 1 && judges == 0) {
                Text("已勾选多个参与模型，请至少勾选一个裁判模型。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (judges > 0 && pool.providers.sumOf { p -> p.models.count { it.judge && it.multimodal } } == 0) {
                Text("当前裁判均为纯文本模型，无法核对截图，建议至少保留一个多模态裁判。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (enabledText > 0 && !pool.hasMultimodalModel()) {
                Text("纯文本模型无法看图，请至少添加一个多模态模型用于识屏。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (state.dirty) Text("有未保存的更改", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
            Text("保存前会逐个检测参与作答和裁判的模型：多模态模型发送本地测试图片，纯文本模型发送文字校验码；" +
                "启用搜索时还会核对工具调用。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(onClick = onSave, enabled = enabled, modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp).testTag("model_save_check")) {
                if (state.saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.saving) "正在检测…" else "检测并保存")
            }
            state.modelCheck?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    color = if (state.modelCheckPassed == false) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary)
            }
            if (state.saving) TextButton(onClick = onCancel, modifier = Modifier.testTag("cancel_model_check")) {
                Text("取消检测")
            }
        }
    }
}

/** 当多模型缺少裁判、或纯文本作答缺少多模态模型时，统计行以错误色显示。 */
private fun enabledCountError(pool: ModelPoolForm): Boolean {
    val enabled = pool.enabledMultimodalCount() + pool.enabledTextCount()
    if (enabled == 0) return true
    if (enabled > 1 && pool.judgeCount() == 0) return true
    return pool.enabledTextCount() > 0 && !pool.hasMultimodalModel()
}

private fun formatRecognition(pool: ModelPoolForm, pair: Pair<String, String>): String {
    val provider = pool.provider(pair.first)
    val name = provider?.title ?: pair.first
    return name + " / " + pair.second
}

/** 指定负责为纯文本模型识屏（转写截图内容）的多模态模型。 */
@Composable
private fun RecognitionSelector(pool: ModelPoolForm, enabled: Boolean, onPoolEdit: (ModelPoolForm) -> Unit) {
    val multimodal = pool.providers.flatMap { p -> p.models.filter { it.multimodal }.map { p.id to it.model } }
    if (multimodal.isEmpty()) return
    val current = pool.effectiveRecognition()
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("识屏模型（把截图转写为文字，供纯文本模型作答）",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("recognition_model")) {
                Text("识屏模型：" + (current?.let { formatRecognition(pool, it) } ?: "自动选择"))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("自动选择") }, onClick = {
                    expanded = false
                    onPoolEdit(pool.copy(recognitionProviderId = "", recognitionModel = ""))
                })
                multimodal.forEach { (providerId, model) ->
                    DropdownMenuItem(text = { Text(formatRecognition(pool, providerId to model)) }, onClick = {
                        expanded = false
                        onPoolEdit(pool.copy(recognitionProviderId = providerId, recognitionModel = model))
                    })
                }
            }
        }
    }
}

@Composable
private fun AddProviderRow(pool: ModelPoolForm, enabled: Boolean,
                          onPoolEdit: (ModelPoolForm) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled,
            modifier = Modifier.testTag("add_provider")) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("添加供应商")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ModelCatalog.presets().forEach { preset ->
                DropdownMenuItem(text = { Text(preset.name) },
                    onClick = { expanded = false; onPoolEdit(pool.addProvider(preset.id)) })
            }
        }
    }
}

@Composable
private fun ProviderEditor(
    provider: ProviderForm,
    pool: ModelPoolForm,
    enabled: Boolean,
    canRemove: Boolean,
    onPoolEdit: (ModelPoolForm) -> Unit,
    onFetchModels: (String) -> Unit,
) {
    var showKey by remember { mutableStateOf(false) }
    var presetMenu by remember { mutableStateOf(false) }
    val preset = ModelCatalog.preset(provider.preset)
    val update: (ProviderForm) -> Unit = { onPoolEdit(pool.replaceProvider(it)) }
    Column(Modifier.fillMaxWidth().testTag("provider_card"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { presetMenu = true }, enabled = enabled,
                    modifier = Modifier.testTag("provider_preset")) {
                    Text(provider.title.ifBlank { "选择供应商预设" } + " ▾", fontWeight = FontWeight.SemiBold)
                }
                DropdownMenu(expanded = presetMenu, onDismissRequest = { presetMenu = false }) {
                    ModelCatalog.presets().forEach { item ->
                        DropdownMenuItem(text = { Text(item.name) }, onClick = {
                            presetMenu = false
                            // 切换预设时仅填充仍为空或仍是旧预设值的地址和名称，避免覆盖用户输入。
                            val keepName = provider.name.isNotBlank() && provider.name != preset.name
                            val keepAddress = provider.address.isNotBlank() && provider.address != preset.address
                            update(provider.copy(preset = item.id,
                                name = if (keepName) provider.name else item.name,
                                address = if (keepAddress) provider.address else item.address))
                        })
                    }
                }
            }
            if (canRemove) {
                IconButton(onClick = { onPoolEdit(pool.removeProvider(provider.id)) }, enabled = enabled,
                    modifier = Modifier.testTag("remove_provider")) {
                    Icon(Icons.Default.Delete, contentDescription = "删除供应商")
                }
            }
        }
        OutlinedTextField(provider.name, { update(provider.copy(name = it)) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("provider_name"), singleLine = true,
            label = { Text("供应商名称") }, placeholder = { Text("例如：DeepSeek") })
        OutlinedTextField(provider.address, { update(provider.copy(address = it)) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("provider_address"), singleLine = true,
            label = { Text("接口地址") }, placeholder = { Text("https://api.example.com/v1") },
            supportingText = { Text("支持基础地址或完整 /chat/completions 地址") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
        OutlinedTextField(provider.key, { update(provider.copy(key = it)) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("provider_key"), singleLine = true,
            label = { Text("API Key") }, placeholder = { Text(preset.keyHint) },
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "隐藏" else "显示") } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next))
        Text("模型（勾选「作答」参与答题；勾选「裁判」负责汇总判定，可多选；类型自动判断，点类型标签可手动切换）",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        provider.models.forEach { model -> ModelRow(provider, model, enabled, onPoolEdit, pool) }
        AddModelRow(provider, enabled, update)
        FilledTonalButton(onClick = { onFetchModels(provider.id) }, enabled = enabled && !provider.catalogLoading,
            modifier = Modifier.fillMaxWidth().testTag("fetch_models")) {
            if (provider.catalogLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(if (provider.catalogLoading) "正在获取可用模型…" else "从云端获取可用模型")
        }
        provider.catalogError?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (provider.catalog.isNotEmpty()) {
            val existing = provider.models.map { it.model }.toSet()
            val available = provider.catalog.filterNot { it.id in existing }
            Text("云端返回 ${provider.catalog.size} 个模型，点击添加（已添加的自动隐藏）：",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (available.isEmpty()) {
                Text("已全部添加。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    available.forEach { cloud ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(cloud.id, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(typeLabel(cloud.multimodal ?: ModelCatalog.guessMultimodal(cloud.id)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = {
                                update(provider.addModel(cloud.id))
                            }, enabled = enabled) { Text("添加") }
                        }
                    }
                }
            }
            TextButton(onClick = { update(provider.copy(catalog = emptyList(), catalogError = null)) }, enabled = enabled) {
                Text("收起模型列表")
            }
        }
    }
}

private fun typeLabel(multimodal: Boolean): String = if (multimodal) "多模态" else "纯文本"

@Composable
private fun ModelRow(provider: ProviderForm, model: ModelForm, enabled: Boolean,
                     onPoolEdit: (ModelPoolForm) -> Unit, pool: ModelPoolForm) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(model.model, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                // 类型默认自动判断；点击标签可手动纠正（自动判断误判时使用）。
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    onClick = { onPoolEdit(pool.toggleMultimodal(provider.id, model.model)) },
                    enabled = enabled, modifier = Modifier.testTag("model_type_" + model.model)) {
                    Text(typeLabel(model.multimodal) + " ⇄", modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = model.enabled, enabled = enabled,
                    onCheckedChange = { onPoolEdit(pool.toggleEnabled(provider.id, model.model)) },
                    modifier = Modifier.testTag("model_enabled_" + model.model))
                Text("作答", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(8.dp))
                Checkbox(checked = model.judge, enabled = enabled,
                    onCheckedChange = { onPoolEdit(pool.toggleJudge(provider.id, model.model)) },
                    modifier = Modifier.testTag("model_judge_" + model.model))
                Text("裁判", style = MaterialTheme.typography.bodySmall)
            }
            if (!model.multimodal) {
                Text("纯文本模型无法看图，作答时使用识屏模型转写的文字。",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = {
            val updated = provider.removeModel(model.model)
            onPoolEdit(pool.replaceProvider(updated))
        }, enabled = enabled) {
            Icon(Icons.Default.Close, contentDescription = "移除模型")
        }
    }
}

@Composable
private fun AddModelRow(provider: ProviderForm, enabled: Boolean, update: (ProviderForm) -> Unit) {
    var draft by remember(provider.id) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = {
        if (draft.isNotBlank()) {
            update(provider.addModel(draft))
            draft = ""
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(draft, { draft = it }, enabled = enabled, modifier = Modifier.weight(1f).testTag("add_model_input"),
            singleLine = true, label = { Text("模型名称") }, placeholder = { Text(ModelCatalog.preset(provider.preset).modelHint) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }))
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = submit, enabled = enabled && draft.isNotBlank()) { Text("添加") }
    }
    // 手动填写模型名时按名称提示类型；若填的是纯文本模型，提示需要多模态模型提供识屏能力。
    val willBeMultimodal = ModelCatalog.guessMultimodal(draft.trim())
    if (draft.isNotBlank() && !willBeMultimodal && !provider.models.any { it.model == draft.trim() }) {
        Text("将按纯文本模型处理：它看不到屏幕，需要至少一个多模态模型负责识屏（可在下方选择识屏模型）。若判断有误，添加后可点击类型标签切换。",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (draft.isNotBlank() && willBeMultimodal && !provider.models.any { it.model == draft.trim() }) {
        Text("将按多模态模型处理：可直接看图，也可被指定为识屏模型。若判断有误，添加后可点击类型标签切换。",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
