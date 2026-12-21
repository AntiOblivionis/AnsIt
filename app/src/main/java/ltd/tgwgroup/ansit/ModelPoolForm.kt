package ltd.tgwgroup.ansit

/**
 * 模型配置界面的可编辑草稿：与 [ModelPool.Provider] 对应，额外保存云端拉取状态等临时 UI 字段。
 * 界面只修改草稿，点击「检测并保存」并通过检测后才写入磁盘。
 */
internal data class ProviderForm(
    val id: String = "",
    val preset: String = "custom",
    val name: String = "",
    val address: String = "",
    val key: String = "",
    val models: List<ModelForm> = emptyList(),
    /** 云端 GET /models 返回的模型列表（含类型推断结果），空表示尚未拉取或已收起。 */
    val catalog: List<ModelCatalog.CloudModel> = emptyList(),
    val catalogLoading: Boolean = false,
    val catalogError: String? = null,
) {
    val title: String get() = name.ifBlank { ModelCatalog.preset(preset).name }

    /** 用于判断草稿是否相对已保存配置发生变化的语义比较键（忽略临时状态）。 */
    fun semantic() = listOf(id, preset, name.trim(), address.trim(), key.trim(),
        models.map { listOf(it.model, it.enabled, it.judge, it.multimodal) })
}

/** 单个模型的草稿：名称、作答/裁判勾选以及是否多模态（支持图片输入）。 */
internal data class ModelForm(
    val model: String = "",
    val enabled: Boolean = false,
    val judge: Boolean = false,
    val multimodal: Boolean = true,
)

internal data class ModelPoolForm(
    val providers: List<ProviderForm> = emptyList(),
    /** 指定给纯文本模型使用的识屏模型；为空表示自动选择第一个多模态模型。 */
    val recognitionProviderId: String = "",
    val recognitionModel: String = "",
) {
    fun semantic(): List<Any> = listOf(providers.map { it.semantic() }, recognitionProviderId, recognitionModel)
}

internal fun ModelPool.toForm() = ModelPoolForm(
    providers.map { provider ->
        ProviderForm(provider.id, provider.preset, provider.name, provider.address, provider.key,
            provider.models.map { ModelForm(it.model, it.enabled, it.judge, it.multimodal) })
    },
    recognitionProviderId(), recognitionModel())

internal fun ModelPoolForm.toModelPool() = ModelPool(providers.map { provider ->
    ModelPool.Provider(provider.id, provider.preset, provider.name.trim(), provider.address.trim(), provider.key.trim(),
        provider.models.map { ModelPool.Model(it.model, it.enabled, it.judge, it.multimodal) })
}).withRecognition(recognitionProviderId, recognitionModel)

internal fun ModelPoolForm.provider(id: String): ProviderForm? = providers.firstOrNull { it.id == id }

internal fun ModelPoolForm.replaceProvider(provider: ProviderForm) =
    copy(providers = providers.map { if (it.id == provider.id) provider else it })

internal fun ModelPoolForm.removeProvider(id: String): ModelPoolForm {
    // 删除的供应商正好是识屏模型来源时，清空指定以回退到自动选择。
    val cleared = if (recognitionProviderId == id) copy(recognitionProviderId = "", recognitionModel = "") else this
    return cleared.copy(providers = cleared.providers.filterNot { it.id == id })
}

internal fun ModelPoolForm.addProvider(presetId: String): ModelPoolForm {
    val preset = ModelCatalog.preset(presetId)
    val base = if (preset.id == "custom") "custom" else preset.id
    var id = base
    var counter = 2
    while (providers.any { it.id == id }) { id = "$base-$counter"; counter++ }
    val provider = ProviderForm(id = id, preset = preset.id,
        name = if (preset.id == "custom") "" else preset.name,
        address = preset.address)
    return copy(providers = providers + provider)
}

/**
 * 向供应商添加一个模型：优先使用云端返回的类型信息，其次按名称关键词推断是否为多模态。
 */
internal fun ProviderForm.addModel(name: String, knownMultimodal: Boolean? = null): ProviderForm {
    val value = name.trim()
    if (value.isEmpty() || models.any { it.model == value }) return this
    val cloud = catalog.firstOrNull { it.id == value }?.multimodal
    val multimodal = knownMultimodal ?: cloud ?: ModelCatalog.guessMultimodal(value)
    return copy(models = models + ModelForm(value, multimodal = multimodal), catalogError = null)
}

internal fun ProviderForm.removeModel(name: String) = copy(models = models.filterNot { it.model == name })

internal fun ProviderForm.updateModel(name: String, transform: (ModelForm) -> ModelForm) =
    copy(models = models.map { if (it.model == name) transform(it) else it })

internal fun ModelPoolForm.toggleEnabled(providerId: String, model: String): ModelPoolForm {
    val provider = provider(providerId) ?: return this
    return replaceProvider(provider.updateModel(model) { it.copy(enabled = !it.enabled) })
}

internal fun ModelPoolForm.toggleJudge(providerId: String, model: String): ModelPoolForm {
    val provider = provider(providerId) ?: return this
    return replaceProvider(provider.updateModel(model) { it.copy(judge = !it.judge) })
}

/** 手动纠正自动判断的模型类型（多模态 / 纯文本），用于关键词推断或云端信息误判时。 */
internal fun ModelPoolForm.toggleMultimodal(providerId: String, model: String): ModelPoolForm {
    val provider = provider(providerId) ?: return this
    return replaceProvider(provider.updateModel(model) { it.copy(multimodal = !it.multimodal) })
}

/** 勾选或取消「作为识屏模型」：同一时间只指定一个识屏模型。 */
internal fun ModelPoolForm.selectRecognition(providerId: String, model: String): ModelPoolForm {
    val current = providers.firstOrNull { it.id == recognitionProviderId }?.models?.firstOrNull { it.model == recognitionModel }
    // 再次点击已选中的识屏模型则取消指定（恢复自动选择）。
    if (current != null && recognitionProviderId == providerId && recognitionModel == model)
        return copy(recognitionProviderId = "", recognitionModel = "")
    return copy(recognitionProviderId = providerId, recognitionModel = model)
}

/** 统计当前已勾选的角色数量，用于界面提示与参数校验展示。 */
internal fun ModelPoolForm.enabledMultimodalCount() =
    providers.sumOf { provider -> provider.models.count { it.enabled && it.multimodal } }

internal fun ModelPoolForm.enabledTextCount() =
    providers.sumOf { provider -> provider.models.count { it.enabled && !it.multimodal } }

internal fun ModelPoolForm.judgeCount() =
    providers.sumOf { provider -> provider.models.count { it.judge } }

internal fun ModelPoolForm.hasMultimodalModel() =
    providers.any { provider -> provider.models.any { it.multimodal } }

/** 返回指定或自动选中的识屏模型（providerId to model），没有多模态模型时返回 null。 */
internal fun ModelPoolForm.effectiveRecognition(): Pair<String, String>? {
    val chosen = provider(recognitionProviderId)?.models?.firstOrNull { it.model == recognitionModel && it.multimodal }
    if (chosen != null) return recognitionProviderId to chosen.model
    val fallback = providers.asSequence().flatMap { p -> p.models.asSequence().filter { it.multimodal }.map { p.id to it.model } }.firstOrNull()
    return fallback
}
