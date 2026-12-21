package ltd.tgwgroup.ansit

import android.app.Application
import android.system.Os
import android.os.SystemClock
import android.util.AtomicFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal enum class Operation { NONE, CHECK, UPDATE, START, STOP, RESTART, ADJUST }
internal enum class RootAccess { UNCHECKED, GRANTED, UNAVAILABLE }
internal data class SearchForm(val enabled: Boolean = false, val key: String = "")
internal data class MainState(
    val pool: ModelPoolForm = ModelPoolForm(),
    val poolLoading: Boolean = true,
    val dirty: Boolean = false,
    val saving: Boolean = false,
    val modelCheck: String? = null,
    val modelCheckPassed: Boolean? = null,
    val search: SearchForm = SearchForm(),
    val searchDirty: Boolean = false,
    val searchSaving: Boolean = false,
    val searchCheck: String? = null,
    val searchCheckPassed: Boolean? = null,
    val promptText: String = "",
    val savedPromptText: String = "",
    val promptLoading: Boolean = true,
    val promptSaving: Boolean = false,
    val promptReadFailed: Boolean = false,
    val operation: Operation = Operation.NONE,
    val root: RootAccess = RootAccess.UNCHECKED,
    val snapshot: RootServiceStarter.Snapshot? = null,
    val hookCurrent: Boolean = false,
    val serviceCurrent: Boolean = false,
    val showGuide: Boolean = false,
    val error: String? = null,
    val checkedAt: Long? = null,
    val overlay: OverlayConfig = OverlayConfig.defaults(),
    val overlayLoading: Boolean = true,
    val overlaySaving: Boolean = false,
    val showAdjustment: Boolean = false,
    val triggerText: String = TriggerConfig.DEFAULT_MS.toString(),
    val triggerHoldMillis: Int = TriggerConfig.DEFAULT_MS,
    val triggerLoading: Boolean = true,
    val triggerSaving: Boolean = false,
    val triggerDirty: Boolean = false,
    val triggerSwap: Boolean = false,
    val triggerSavedSwap: Boolean = false,
    val triggerNote: String? = null,
    val triggerError: Boolean = false,
) {
    val busy get() = operation != Operation.NONE
    val service get() = snapshot?.state ?: RootServiceStarter.State.UNKNOWN
    val promptDirty get() = promptReadFailed || promptText != savedPromptText
}
internal data class UiNotice(val text: String, val saved: Boolean = false)

internal class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("setup", 0)
    private val apk = application.applicationInfo.sourceDir
    private val configFile = File(application.filesDir, ModelPool.FILE_NAME)
    private val legacyConfigFile = File(application.filesDir, ApiConfig.FILE_NAME)
    private val logFile = File(application.filesDir, "root-service.log")
    private val digest by lazy { BuildIdentity.digest(apk) }
    private var savedPool: ModelPoolForm? = null
    private var savedSearch: SearchForm? = null
    private val searchFile = File(application.filesDir, SearchConfig.FILE_NAME)
    private val triggerFile = File(application.filesDir, TriggerConfig.FILE_NAME)
    private val promptFile = File(application.filesDir, AnswerPromptConfig.FILE_NAME)
    private val checks = ConfigurationChecks()
    private var validationCall: LlmCall? = null
    private var lastControlFinished = -1L
    private val mutable = MutableStateFlow(MainState(showGuide = !prefs.getBoolean("guide_seen", false)))
    val state = mutable.asStateFlow()
    private val notices = Channel<UiNotice>(Channel.BUFFERED)
    val events = notices.receiveAsFlow()
    private val backend = object : ServiceController.Backend {
        override fun inspect() = RootServiceStarter.inspect(apk)
        override fun start() = RootServiceStarter.start(apk, logFile)
        override fun stop() = RootServiceStarter.stop(apk)
    }

    init {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                try { ModelPool.load(configFile, legacyConfigFile).toForm() }
                catch (_: Exception) { null }
            }
            savedPool = loaded
            mutable.update {
                if (!it.dirty && loaded != null) it.copy(pool = loaded, poolLoading = false) else it.copy(poolLoading = false)
            }
            val layout = withContext(Dispatchers.IO) {
                try { OverlayConfig.read(File(application.filesDir, OverlayConfig.FILE_NAME)) }
                catch (_: Exception) { OverlayConfig.defaults() }
            }
            mutable.update { it.copy(overlay = layout, overlayLoading = false) }
            val search = withContext(Dispatchers.IO) {
                try { SearchConfig.read(searchFile).let { SearchForm(it.enabled, it.key) } }
                catch (_: Exception) { SearchForm() }
            }
            savedSearch = search
            mutable.update { if (!it.searchDirty) it.copy(search = search) else it }
            val prompt = withContext(Dispatchers.IO) {
                try { AnswerPromptConfig.read(promptFile).text() }
                catch (_: Exception) { null }
            }
            mutable.update {
                it.copy(promptText = prompt.orEmpty(), savedPromptText = prompt.orEmpty(), promptLoading = false,
                    promptReadFailed = prompt == null)
            }
            val trigger = withContext(Dispatchers.IO) { try { TriggerConfig.read(triggerFile) } catch (_: Exception) { null } }
            mutable.update {
                it.copy(triggerText = (trigger?.holdMillis ?: TriggerConfig.DEFAULT_MS).toString(),
                    triggerHoldMillis = trigger?.holdMillis ?: TriggerConfig.DEFAULT_MS,
                    triggerSwap = trigger?.swapTaps ?: false, triggerSavedSwap = trigger?.swapTaps ?: false,
                    triggerLoading = false, triggerDirty = trigger == null, triggerError = trigger == null,
                    triggerNote = if (trigger == null) "触发设置读取失败，请重新保存" else null)
            }
        }
    }

    fun editPool(pool: ModelPoolForm) {
        mutable.update { it.copy(pool = pool, dirty = pool.semantic() != savedPool?.semantic(),
            modelCheck = null, modelCheckPassed = null) }
    }
    fun editSearch(form: SearchForm) {
        mutable.update { it.copy(search = form, searchDirty = form != savedSearch, searchCheck = null, searchCheckPassed = null) }
    }
    fun editAnswerPrompt(text: String) {
        mutable.update { if (it.promptLoading || it.promptSaving) it else it.copy(promptText = text) }
    }
    fun saveAnswerPrompt() {
        val current = state.value
        if (current.promptLoading || current.promptSaving || !current.promptDirty ||
            current.promptText.length > AnswerPromptConfig.MAX_LENGTH) return
        val config = AnswerPromptConfig(current.promptText)
        mutable.update { it.copy(promptSaving = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { PrivateSettings.write(promptFile, config.json()) }
                mutable.update { it.copy(promptText = config.text(), savedPromptText = config.text(), promptReadFailed = false) }
                val message = if (config.text().isEmpty()) "已恢复默认提示词，下次答题时生效"
                    else "提示词已保存，下次答题时生效"
                notices.send(UiNotice(message, saved = true))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notices.send(UiNotice("提示词保存失败，请重试")) }
            finally { mutable.update { it.copy(promptSaving = false) } }
        }
    }
    fun editTrigger(value: String) {
        mutable.update { it.copy(triggerText = value,
            triggerDirty = value.toIntOrNull() != it.triggerHoldMillis || it.triggerSwap != it.triggerSavedSwap,
            triggerNote = null, triggerError = false) }
    }
    fun editTriggerSwap(value: Boolean) {
        mutable.update { it.copy(triggerSwap = value,
            triggerDirty = it.triggerText.toIntOrNull() != it.triggerHoldMillis || value != it.triggerSavedSwap,
            triggerNote = null, triggerError = false) }
    }
    fun saveTrigger() {
        if (state.value.triggerLoading || state.value.triggerSaving) return
        val millis = state.value.triggerText.toIntOrNull()
        if (millis == null || millis !in TriggerConfig.MIN_MS..TriggerConfig.MAX_MS) {
            mutable.update { it.copy(triggerNote = "请输入 200–3000 的整数毫秒", triggerError = true) }
            return
        }
        mutable.update { it.copy(triggerSaving = true, triggerNote = null, triggerError = false) }
        viewModelScope.launch {
            try {
                val swap = state.value.triggerSwap
                withContext(Dispatchers.IO) { PrivateSettings.write(triggerFile, TriggerConfig(millis, swap).json()) }
                val message = "已保存，从下一次长按开始使用新设置"
                mutable.update { it.copy(triggerText = millis.toString(), triggerHoldMillis = millis,
                    triggerSavedSwap = swap, triggerDirty = false, triggerNote = message) }
                notices.send(UiNotice(message, saved = true))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(triggerNote = "未能确认触发设置保存，请重试", triggerError = true) } }
            finally { mutable.update { it.copy(triggerSaving = false) } }
        }
    }
    fun cancelValidation() { validationCall?.cancel() }

    /** Fetches the model id list for one provider without touching the saved configuration. */
    fun fetchModels(providerId: String) {
        val provider = state.value.pool.provider(providerId) ?: return
        if (provider.catalogLoading) return
        val call = LlmCall()
        mutable.update { it.copy(pool = it.pool.replaceProvider(provider.copy(catalogLoading = true, catalogError = null))) }
        viewModelScope.launch {
            try {
                val ids = withContext(Dispatchers.IO) { ModelCatalog.fetchModels(call, provider.address, provider.key) }
                mutable.update { current ->
                    val fresh = current.pool.provider(providerId) ?: return@update current
                    current.copy(pool = current.pool.replaceProvider(fresh.copy(catalog = ids, catalogLoading = false,
                        catalogError = if (ids.isEmpty()) "未返回可用模型，请手动填写模型名称" else null)))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val message = error.message ?: "获取模型列表失败，请手动填写模型名称"
                mutable.update { current ->
                    val fresh = current.pool.provider(providerId) ?: return@update current
                    current.copy(pool = current.pool.replaceProvider(fresh.copy(catalogLoading = false, catalogError = message)))
                }
            }
        }
    }

    fun saveSearch() {
        if (state.value.saving || state.value.searchSaving) return
        val form = state.value.search
        val call = LlmCall()
        validationCall = call
        mutable.update { it.copy(searchSaving = true, searchCheck = null, searchCheckPassed = null) }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val config = SearchConfig(form.enabled, form.key)
                    // 与上游一致：用首个参与作答的多模态模型验证图片与工具调用能力；
                    // 纯文本模型无法识屏，不作为搜索工具检测对象。
                    val model = if (config.enabled) {
                        try {
                            ModelPool.load(configFile, legacyConfigFile).enabledEntries()
                                .firstOrNull { it.enabled && it.multimodal }?.toApiConfig()
                        } catch (_: Exception) { null }
                    } else null
                    checks.saveSearch(call, config, model, searchFile)
                }
                savedSearch = form
                val message = result + "，已保存"
                mutable.update { it.copy(searchDirty = it.search != form, searchCheck = message,
                    searchCheckPassed = if (!form.enabled) null else true) }
                notices.send(UiNotice(message, saved = true))
            } catch (cancelled: CancellationException) {
                if (!kotlin.coroutines.coroutineContext.isActive) throw cancelled
                mutable.update { it.copy(searchCheck = "检测已取消，原配置未更改", searchCheckPassed = null) }
            } catch (error: Exception) {
                val message = validationMessage(error)
                mutable.update { it.copy(searchCheck = message, searchCheckPassed = false) }
                notices.send(UiNotice(message))
            } finally {
                if (validationCall === call) validationCall = null
                mutable.update { it.copy(searchSaving = false) }
            }
        }
    }

    fun showAdjustment() {
        if (state.value.overlayLoading || state.value.busy) return
        if (state.value.service != RootServiceStarter.State.RUNNING) {
            mutable.update { it.copy(showAdjustment = true) }
            return
        }
        mutable.update { it.copy(operation = Operation.ADJUST) }
        viewModelScope.launch {
            try {
                val actual = withContext(Dispatchers.IO) {
                    RootServiceStarter.prepareAdjustment(apk)
                    backend.inspect()
                }
                applySnapshot(actual)
                mutable.update { it.copy(showAdjustment = true) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { recover(error) }
            finally { lastControlFinished = SystemClock.elapsedRealtime(); mutable.update { it.copy(operation = Operation.NONE) } }
        }
    }
    fun cancelAdjustment() {
        if (!state.value.overlaySaving) mutable.update { it.copy(showAdjustment = false) }
    }
    fun saveOverlay(config: OverlayConfig) {
        if (state.value.overlaySaving) return
        mutable.update { it.copy(overlaySaving = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val target = AtomicFile(File(getApplication<Application>().filesDir, OverlayConfig.FILE_NAME))
                    val output = target.startWrite()
                    try {
                        Os.fchmod(output.fd, 0x180)
                        output.write(config.json().toString().toByteArray(Charsets.UTF_8))
                        target.finishWrite(output)
                    } catch (error: Exception) { target.failWrite(output); throw error }
                }
                var message = "显示设置已保存，下次识屏使用新布局"
                if (state.value.service == RootServiceStarter.State.RUNNING) {
                    val refreshed = withContext(Dispatchers.IO) {
                        try { RootServiceStarter.refreshOverlay(apk); true } catch (_: Exception) { false }
                    }
                    message = if (refreshed) "显示设置已保存，后续答案使用新布局"
                        else "显示设置已保存；未确认当前答案刷新，下次识屏时生效"
                }
                mutable.update { it.copy(overlay = config, showAdjustment = false) }
                notices.send(UiNotice(message))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notices.send(UiNotice("显示设置保存失败，请重试")) }
            finally { mutable.update { it.copy(overlaySaving = false) } }
        }
    }

    fun save() {
        if (state.value.saving || state.value.searchSaving) return
        val form = state.value.pool
        val call = LlmCall()
        validationCall = call
        mutable.update { it.copy(saving = true, modelCheck = null, modelCheckPassed = null) }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val pool = form.toModelPool()
                    val search = try { SearchConfig.read(searchFile) } catch (_: Exception) { SearchConfig.disabled() }
                    // 先校验并检测全部模型，通过后才写入 model-pool.json。
                    checks.savePool(call, pool, search.enabled, configFile).message()
                }
                savedPool = form
                val message = result + "，已保存"
                mutable.update { it.copy(dirty = it.pool.semantic() != form.semantic(), modelCheck = message, modelCheckPassed = true) }
                notices.send(UiNotice(message, saved = true))
            } catch (cancelled: CancellationException) {
                if (!kotlin.coroutines.coroutineContext.isActive) throw cancelled
                mutable.update { it.copy(modelCheck = "检测已取消，原配置未更改", modelCheckPassed = null) }
            }
            catch (error: Exception) {
                val message = validationMessage(error)
                mutable.update { it.copy(modelCheck = message, modelCheckPassed = false) }
                notices.send(UiNotice(message))
            } finally {
                if (validationCall === call) validationCall = null
                mutable.update { it.copy(saving = false) }
            }
        }
    }
    private fun validationMessage(error: Exception) = when (error) {
        is PrivateSettings.SaveNotConfirmed -> error.message ?: "未能确认配置保存，请重试"
        is ModelPool.Invalid, is ApiConfig.Invalid, is SearchConfig.Invalid, is LlmCall.Failure ->
            (error.message ?: "检测失败") + "；原配置未更改"
        else -> "检测或保存失败，请检查配置与网络后重试；原配置未更改"
    }
    override fun onCleared() { validationCall?.cancel(); super.onCleared() }

    fun onForeground() {
        // Every foreground entry verifies the live processes, including the first entry after an upgrade.
        // Coalesce an immediate return from the root authorization dialog with the check just completed.
        if (lastControlFinished >= 0 && SystemClock.elapsedRealtime() - lastControlFinished < 2000) return
        check()
    }

    fun showGuide() { mutable.update { it.copy(showGuide = true) } }
    fun dismissGuide() {
        prefs.edit().putBoolean("guide_seen", true).apply()
        mutable.update { it.copy(showGuide = false) }
    }

    fun check() = operate(Operation.CHECK) {
        ServiceController.reconcile(backend, digest) {
            mutable.update { it.copy(operation = Operation.UPDATE) }
        }
    }

    fun toggle() {
        when (state.value.service) {
            RootServiceStarter.State.RUNNING -> operate(Operation.STOP) { ServiceController.stop(backend) }
            RootServiceStarter.State.STOPPED -> operate(Operation.START) {
                if (state.value.dirty) throw ModelPool.Invalid("请先保存当前模型配置")
                try {
                    ModelPool.load(configFile, legacyConfigFile).validateForUse()
                } catch (error: ModelPool.Invalid) { throw error }
                ServiceController.start(backend, digest)
            }
            RootServiceStarter.State.UNKNOWN -> check()
        }
    }

    fun restartSystemUi() {
        if (state.value.busy) return
        mutable.update { it.copy(operation = Operation.RESTART, error = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { RootServiceStarter.restartSystemUi(apk) }
                // One restart request followed by a bounded readiness check; never a restart watchdog.
                for (attempt in 0 until 4) {
                    delay(1500)
                    val current = withContext(Dispatchers.IO) { backend.inspect() }
                    applySnapshot(current)
                    if (state.value.hookCurrent) break
                }
                notices.send(UiNotice(if (state.value.hookCurrent) "系统界面已加载当前版本模块" else "已发送重启请求；若仍未加载，请确认 LSPosed 作用域后重新检查"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { recover(error) }
            finally { lastControlFinished = SystemClock.elapsedRealtime(); mutable.update { it.copy(operation = Operation.NONE) } }
        }
    }

    private fun operate(operation: Operation, work: () -> RootServiceStarter.Snapshot) {
        if (state.value.busy) return
        // Keep the last confirmed state and button label while checking in the background.
        mutable.update { it.copy(operation = operation, error = null) }
        viewModelScope.launch {
            try {
                val actual = withContext(Dispatchers.IO) { work() }
                applySnapshot(actual)
                if (state.value.operation == Operation.UPDATE) notices.send(UiNotice("Root 服务已更新到当前版本"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { recover(error) }
            finally { lastControlFinished = SystemClock.elapsedRealtime(); mutable.update { it.copy(operation = Operation.NONE) } }
        }
    }

    private suspend fun applySnapshot(snapshot: RootServiceStarter.Snapshot) {
        val expected = withContext(Dispatchers.IO) { digest }
        mutable.update {
            it.copy(snapshot = snapshot, root = RootAccess.GRANTED,
                serviceCurrent = snapshot.serviceCurrent(expected), hookCurrent = snapshot.hookCurrent(expected),
                checkedAt = System.currentTimeMillis())
        }
    }

    private suspend fun recover(error: Exception) {
        // A denied read must not immediately ask for root a second time. Re-read only after a mutation.
        val mutated = state.value.operation in setOf(Operation.START, Operation.STOP, Operation.UPDATE, Operation.RESTART, Operation.ADJUST)
        if (error is ModelPool.Invalid || error is ApiConfig.Invalid) {
            val message = error.message ?: "请先保存模型配置"
            mutable.update { it.copy(error = message) }
            notices.send(UiNotice(message))
            return
        }
        val actual = if (mutated) withContext(Dispatchers.IO) { try { backend.inspect() } catch (_: Exception) { null } } else null
        if (actual != null) applySnapshot(actual)
        else mutable.update { it.copy(snapshot = null, root = RootAccess.UNAVAILABLE, hookCurrent = false, serviceCurrent = false) }
        val message = when (error) {
            is ModelPool.Invalid, is IOException -> error.message ?: "操作失败，请重试"
            else -> "自检失败，请确认 Root 授权后重新检查"
        }
        mutable.update { it.copy(error = message) }
        notices.send(UiNotice(message))
    }
}
