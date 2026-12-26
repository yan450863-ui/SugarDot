package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.engine.*
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import kotlinx.coroutines.*

@Composable
internal fun GitVersionAction(repository: WorkspaceRepository, session: String, directory: String?, folder: String,
                              hash: String, branch: Boolean, close: (String?) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf((if (branch) "branch-" else "copy-") + hash.take(7)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val valid = name.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}"))
    AlertDialog(onDismissRequest = { if (!busy) close(null) },
        title = { Text(if (branch) "新建分支" else "恢复为副本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(folder + " · " + hash.take(7))
                Text(if (branch) "从此版本创建分支，当前分支保持不变。" else
                    (if (folder == ".") "在仓库内新建目录，副本会显示为未跟踪文件。" else "在仓库旁新建目录。") + "保留当前文件，副本不含 Git 历史。")
                OutlinedTextField(name, { name = it; error = null }, singleLine = true, enabled = !busy,
                    label = { Text(if (branch) "分支名" else "新目录名") }, isError = !valid)
                if (!valid) Text("用字母或数字开头，可含 - 和 _，最多 48 位")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton(enabled = valid && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            readGitHistory(context, repository, session, directory, folder, hash,
                                operation = GitOperation(branch, name))
                        }
                        if (result?.patch != null) close(result.patch)
                        else error = result?.message ?: "请刷新版本树"
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "操作未确认，请刷新后检查" }
                    finally { busy = false }
                }
            }) { Text(if (busy) "处理中…" else if (branch) "创建分支" else "创建副本") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = { close(null) }) { Text("取消") } })
}
