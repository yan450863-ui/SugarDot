package io.github.jackwener.dsh.feature.runtime

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.engine.*
import io.github.jackwener.dsh.core.engine.LinuxExtension.Module
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Version
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import javax.inject.Inject

internal data class LinuxSetupState(
    val checked: Boolean = false,
    val ready: Boolean = false,
    val repair: Boolean = false,
    val kit: ProgrammingKit.Versions = ProgrammingKit.Versions(),
    val linuxOn: Boolean = true,
    val androidOn: Boolean = true,
    val cached: Boolean = false,
    val canDownload: Boolean = false,
    val busy: Boolean = false,
    val transferring: Boolean = false,
    val status: String = "",
    val percent: Int? = null,
    val confirm: ModuleAction? = null,
    val notice: ModuleNotice? = null,
)

internal class ModuleNotice(val text: String, val failure: Boolean = false)
internal sealed interface ModuleAction {
    data object RemoveLinux : ModuleAction
    data class RemoveKit(val version: Version) : ModuleAction
    data class LoadLinux(val target: LinuxV2Manifest?, val imported: File? = null) : ModuleAction
    data class LoadKit(val plan: KitSources) : ModuleAction
}

@HiltViewModel
internal class LinuxSetupViewModel @Inject constructor(@ApplicationContext private val context: Context) : ViewModel() {
    private val current = MutableStateFlow(LinuxSetupState())
    val state = current.asStateFlow()
    private var operation: Job? = null
    private var inspection: Job? = null

    private fun label(id: Int) = context.getString(id)
    fun refresh() {
        if (current.value.busy || current.value.confirm != null) return
        inspection?.cancel()
        inspection = viewModelScope.launch {
            val before = current.value
            val result = runCatching { inspect() }
            ensureActive()
            val next = result.getOrNull()?.copy(notice = before.notice) ?: before.copy(checked = true,
                notice = ModuleNotice(result.exceptionOrNull()?.message ?: label(R.string.module_failed), true))
            current.compareAndSet(before, next)
        }
    }

    private suspend fun inspect() = withContext(Dispatchers.IO) {
        val root = LinuxRuntimeInstaller.installedRoot(context)
        LinuxSetupState(checked = true, ready = root != null,
            kit = ProgrammingKit.versions(root),
            linuxOn = LinuxExtension.enabled(context, Module.Linux),
            androidOn = LinuxExtension.enabled(context, Module.Android),
            cached = root == null && LinuxRuntimeInstaller.isPackageAvailable(context),
            canDownload = LinuxDependencyDownload.isAvailable(context),
            repair = root == null && LinuxExtension.needsRepair(context))
    }

    fun consume(notice: ModuleNotice) {
        current.update { if (it.notice === notice) it.copy(notice = null) else it }
    }

    fun cancelDownload() { if (current.value.transferring) operation?.cancel() }

    private fun process(title: String, action: suspend (LinuxSetupState) -> ModuleNotice?) {
        val before = current.value
        if (!before.checked || before.busy || before.confirm != null) return
        inspection?.cancel()
        current.value = before.copy(busy = true, status = title, notice = null)
        operation = viewModelScope.launch {
            val notice = try {
                withContext(Dispatchers.IO) { action(before) }
            } catch (_: CancellationException) {
                null
            } catch (failure: Exception) {
                ModuleNotice(failure.message?.take(180) ?: label(R.string.module_failed), true)
            }
            withContext(NonCancellable) {
                val updated = runCatching { inspect() }.getOrElse { before }
                current.value = updated.copy(notice = notice, confirm = current.value.confirm)
            }
        }
    }

    fun setEnabled(module: Module, enabled: Boolean) = process("") {
        LinuxExtension.setEnabled(context, module, enabled)
        null // Feedback is driven by the confirmed value through DSwitch.
    }

    fun dismissConfirmation() {
        val pending = current.value.confirm
        current.update { it.copy(confirm = null) }
        if (pending is ModuleAction.LoadLinux) pending.imported?.delete()
    }

    override fun onCleared() { dismissConfirmation() }

    fun requestRemoval(module: Module) {
        val before = current.value
        if (before.busy || before.confirm != null) return
        val action = when (module) {
            Module.Linux -> ModuleAction.RemoveLinux
            Module.Android -> ModuleAction.RemoveKit(before.kit.removable ?: return)
        }
        current.value = before.copy(confirm = action)
    }

    fun accept(action: ModuleAction) {
        if (current.value.busy || current.value.confirm !== action) return
        current.update { it.copy(confirm = null) }
        when (action) {
            ModuleAction.RemoveLinux -> process(label(R.string.module_uninstalling)) {
                LinuxExtension.remove(context, confirmed = true)
                ModuleNotice(label(R.string.module_removed))
            }
            is ModuleAction.RemoveKit -> process(label(R.string.module_uninstalling)) {
                ProgrammingKit.remove(context, action.version)
                runCatching { KitDownload.clear(context) }
                ModuleNotice(label(R.string.module_removed))
            }
            is ModuleAction.LoadLinux -> process(label(R.string.module_preparing)) { before ->
                try { loadLinux(before, action.target, action.imported) } finally { action.imported?.delete() }
            }
            is ModuleAction.LoadKit -> process(label(R.string.module_preparing)) { before ->
                loadKit(before, action.plan)
            }
        }
    }

    private suspend fun loadKit(before: LinuxSetupState, plan: KitSources): ModuleNotice {
        check(before.ready && before.linuxOn) { label(R.string.module_need_linux) }
        val parts = transfer { KitDownload.fetch(context, plan, progress()) }
        ProgrammingKit.installOnline(context, plan, parts)
        runCatching { KitDownload.clear(context) }
        return ModuleNotice(label(if (before.kit.removable == null) R.string.module_installed else R.string.module_updated))
    }

    fun installMissing(withKit: Boolean) = process(label(R.string.module_preparing)) { before ->
        if (before.repair) return@process ModuleNotice(label(R.string.overview_broken), true)
        val installed = if (!before.ready) loadLinux(before, null, null) else null
        if (!withKit) return@process installed
        val after = inspect()
        if (after.kit.v2 == ProgrammingKit.State.Installed) return@process installed
        loadKit(after, KitSources.bundled(context))
    }

    fun linux() = process(label(R.string.module_preparing)) { before ->
        if (!before.ready && !before.repair) return@process loadLinux(before, null, null)
        val target = if (before.ready) LinuxDependencyDownload.checkUpdate(context) else null
        if (target == null && before.ready) return@process ModuleNotice(label(R.string.module_current))
        current.update { it.copy(confirm = ModuleAction.LoadLinux(target)) }
        null
    }

    fun android() = process(label(R.string.module_preparing)) { before ->
        check(before.ready && before.linuxOn) { label(R.string.module_need_linux) }
        val base = KitSources.bundled(context)
        val plan = if (before.kit.revision >= base.revision) KitDownload.latest(context, base) else base
        if (!before.kit.accepts(Version.V2, plan.revision)) return@process ModuleNotice(label(R.string.module_current))
        current.update { it.copy(confirm = ModuleAction.LoadKit(plan)) }
        null
    }

    fun importPackage(uri: Uri?) {
        if (uri == null) return
        process(label(R.string.module_recognizing)) { before ->
            val item = ModuleImport.read(context, uri) {}
            var retained = false
            try {
                when (item.kind) {
                    ModuleImport.Kind.Linux -> when {
                        before.ready && item.update == null -> ModuleNotice(label(R.string.module_duplicate))
                        before.ready || before.repair -> {
                            current.update { it.copy(confirm = ModuleAction.LoadLinux(item.update, item.file)) }
                            retained = true
                            null
                        }
                        else -> loadLinux(before, item.update, item.file)
                    }
                    else -> {
                        val version = if (item.kind == ModuleImport.Kind.Java) Version.V1 else Version.V2
                        check(before.ready && before.linuxOn) { label(R.string.module_need_linux) }
                        if (!before.kit.accepts(version)) return@process ModuleNotice(label(R.string.module_duplicate))
                        current.update { it.copy(status = label(R.string.module_installing)) }
                        ProgrammingKit.install(context, item.file, version)
                        runCatching { KitDownload.clear(context) }
                        ModuleNotice(label(if (before.kit.removable == null) R.string.module_installed else R.string.module_updated))
                    }
                }
            } finally { if (!retained) item.file.delete() }
        }
    }

    private suspend fun loadLinux(before: LinuxSetupState, target: LinuxV2Manifest?, local: File?): ModuleNotice {
        val archive = local ?: if (!before.cached || target != null) transfer {
            LinuxDependencyDownload.download(context, progress(), target)
        } else null
        currentCoroutineContext().ensureActive()
        current.update { it.copy(status = label(R.string.module_installing)) }
        LinuxToolsLifecycle.whileIdle {
            if (target != null) {
                LinuxRuntimeInstaller.update(context, target, requireNotNull(archive), progress())
            } else {
                check(!LinuxRuntimeInstaller.isRuntimeInstalled(context)) { label(R.string.module_duplicate) }
                if (archive != null) LinuxRuntimeInstaller.importPackage(context, Uri.fromFile(archive), progress())
                current.update { it.copy(percent = null) }
                if (before.repair) LinuxRuntimeInstaller.repair(context) else LinuxRuntimeInstaller.install(context)
            }
        }
        archive?.delete()
        return ModuleNotice(label(if (before.ready || before.repair) R.string.module_updated else R.string.module_installed))
    }

    private suspend fun <T> transfer(download: suspend () -> T): T {
        current.update { it.copy(transferring = true, status = label(R.string.module_downloading), percent = 0) }
        val files = download()
        current.update { it.copy(transferring = false, status = label(R.string.module_installing), percent = null) }
        currentCoroutineContext().ensureActive()
        return files
    }

    private fun progress(): (Long, Long) -> Unit = { done, total ->
        if (total > 0) {
            val percent = (done * 100 / total).toInt().coerceIn(0, 100)
            current.update { if (it.percent != percent) it.copy(percent = percent) else it }
        }
    }
}
