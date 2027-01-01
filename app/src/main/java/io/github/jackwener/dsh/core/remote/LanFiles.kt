package io.github.jackwener.dsh.core.remote

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import io.github.jackwener.dsh.core.engine.JsonRpcException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Pairing survives a restart. The choice of a computer is confined to this phone chat. */
internal class LanFiles(private val context: Context, private val target: suspend (RemoteHost) -> SshTarget?) {
    constructor(context: Context, hosts: RemoteHostStore) : this(context, { host ->
        hosts.get(host.id)?.takeIf { it.copy(relayEnabled = host.relayEnabled, coopTrusted = host.coopTrusted) == host }?.let(hosts::target)
    })
    internal class Link(val host: RemoteHost, val folder: String, val tools: LanCapabilities? = null)
    private val selected = MutableStateFlow<Map<String, Link>>(emptyMap())
    val links = selected.asStateFlow()
    private val work = ConcurrentHashMap<String, Job>()
    private val resolver get() = context.contentResolver

    fun forget(id: String) {
        selected.update { it - id }
        work[id]?.cancel()
    }
    fun forgetHost(hostId: String) {
        selected.value.filterValues { it.host.id == hostId }.keys.forEach(::forget)
    }

    private suspend fun <T> use(
        id: String, host: RemoteHost, link: Link?, allowed: suspend () -> Boolean = { true },
        action: suspend (LanTransfer, suspend () -> Unit) -> T,
    ): T = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        if (work.putIfAbsent(id,job) != null) throw LanFailure("正在处理另一项文件请求。")
        try {
            suspend fun checkActive() {
                currentCoroutineContext().ensureActive()
                if ((link != null && selected.value[id] !== link) || !allowed()) throw LanFailure("当前对话已断开或已切换为只读。")
            }
            checkActive()
            if (!host.filesOnly || host.shareApiKey || host.hostKey == null || host.hostKeyFingerprint == null) throw LanFailure("设备已变更，请重新选择。")
            // Dedicated short-lived channel: no phone credentials, app env, session history or reverse RPC.
            val launch = RemoteRuntime.Launch("lan-" + UUID.randomUUID(), "", "files", "", "", emptyList())
            val ssh = target(host) ?: throw LanFailure("设备已变化，请重新选择。")
            val channelScope = this
            var opened: RemoteRuntime? = null
            try {
                val rt = withTimeout(25_000) {
                    RemoteRuntime.start(ssh, launch, channelScope,
                        { _,_ -> throw JsonRpcException(-32601, "File channel only") }, { _,_ -> }, {}).also { opened = it }
                }
                if (!rt.filesOnly || rt.desktop || rt.assistants) throw LanFailure("请扫描电脑「局域网文件」的配对码。")
                val transfer = LanTransfer { method, params ->
                    checkActive()
                    val response = withTimeout(30_000) { rt.peer.request(method,params).jsonObject }
                    checkActive()
                    response
                }
                action(transfer, ::checkActive)
            } finally { opened?.close() }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw LanFailure("局域网响应超时。请检查电脑的共享状态和接收目录。")
        } catch (e: RemoteException) {
            throw LanFailure(RemoteErrors.message(context,e))
        } catch (e: JsonRpcException) {
            throw LanFailure("连接已中断，请核对文件后再试。")
        } finally { work.remove(id,job) }
    }

    suspend fun select(id: String, host: RemoteHost) = use(id, host, null) { transfer, check ->
        val (folder, tools) = transfer.info()
        if (!host.workspaceTools && tools != null) throw LanFailure("电脑工具与原配对类型不同，请重新扫码。")
        val link = Link(host,folder,tools)
        if (target(host) == null) throw LanFailure("配对已变化，请重新选择。")
        check()
        selected.update { it + (id to link) }
        link
    }

    suspend fun find(id: String, link: Link, query: String) =
        use(id, link.host, link) { transfer, _ -> transfer.find(query) }

    suspend fun jobs(id: String, link: Link, action: String, args: JsonObject, allowed: suspend () -> Boolean): List<LanReceipt> =
        use(id, link.host, link, allowed) { transfer, _ ->
            val tools = link.tools ?: throw LanFailure("请扫描电脑工具的配对码。")
            val room = UUID.nameUUIDFromBytes((link.host.id + "/" + id).toByteArray()).toString()
            transfer.jobs(tools,room,action,args)
        }

    suspend fun fetch(id: String, link: Link, path: String, allowed: suspend () -> Boolean,
                      progress: (Long,Long) -> Unit = {_,_->}): String =
        use(id, link.host, link, allowed) { transfer, check ->
            val name = lanName(path)
            val folder = "Download/SugarDot"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME,name)
                put(MediaStore.MediaColumns.RELATIVE_PATH,folder)
                put(MediaStore.MediaColumns.IS_PENDING,1)
                put(MediaStore.MediaColumns.MIME_TYPE, MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(name.substringAfterLast('.').lowercase()) ?: "application/octet-stream")
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw LanFailure("无法创建下载文件。")
            var done = false
            try {
                val stream = resolver.openOutputStream(uri) ?: throw LanFailure("无法写入下载目录。")
                val bytes = stream.use { transfer.download(path,it,progress) }
                val saved = metadata(uri).first
                val count = resolver.openFileDescriptor(uri,"r")?.use { it.statSize }
                if (count != bytes) throw LanFailure("文件长度未核实，已取消保存。")
                check()
                if (resolver.update(uri,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },null,null) != 1)
                    throw LanFailure("文件保存未确认。")
                done = true
                "$folder/$saved"
            } finally {
                if (!done) runCatching { resolver.delete(uri,null,null) }
            }
        }

    private fun metadata(uri: Uri): Pair<String,Long> = resolver.query(uri,
        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),null,null,null)?.use {
        if (!it.moveToFirst() || it.isNull(0)) null else it.getString(0) to if (it.isNull(1)) -1L else it.getLong(1)
    } ?: throw LanFailure("无法读取文件信息。")

    // Only a user-selected document URI. Model arguments never supply a local path.
    suspend fun send(id: String, link: Link, uri: Uri, allowed: suspend () -> Boolean,
                     progress: (Long,Long) -> Unit): String = use(id,link.host,link,allowed) { transfer,_ ->
        if (uri.scheme != "content") throw LanFailure("请用系统文件选择器选取文件。")
        val (name, size) = metadata(uri)
        if (size > LAN_LIMIT) throw LanFailure("文件超过 512 MB。")
        val input = resolver.openInputStream(uri) ?: throw LanFailure("无法打开所选文件。")
        input.use { transfer.upload(name,size,it,progress) }
    }
}
