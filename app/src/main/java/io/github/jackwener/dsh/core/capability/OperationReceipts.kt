package io.github.jackwener.dsh.core.capability

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

internal enum class ReceiptStatus { WaitingForUser, Completed, Failed, Unknown }

internal data class OperationReceipt(val status: ReceiptStatus, val detail: String?)

internal class OperationReceipts(context: Context) {
    private val preferences = context.getSharedPreferences("operation_receipts", Context.MODE_PRIVATE)

    private fun key(kind: String, scope: String, operation: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$kind\u0000$scope\u0000$operation".toByteArray()).joinToString("") { "%02x".format(it) }

    suspend fun read(kind: String, scope: String, operation: String): OperationReceipt? = withContext(Dispatchers.IO) {
        preferences.getString(key(kind, scope, operation), null)?.let {
            val value = JSONObject(it)
            OperationReceipt(ReceiptStatus.valueOf(value.getString("status")), value.optString("detail").takeIf(String::isNotEmpty))
        }
    }

    suspend fun latest(kind: String): OperationReceipt? = read(kind, "", "latest")

    suspend fun write(kind: String, scope: String, operation: String, status: ReceiptStatus, detail: String? = null, latest: Boolean = false) =
        withContext(Dispatchers.IO) {
            val value = JSONObject().put("status", status.name).put("detail", detail).toString()
            val edit = preferences.edit().putString(key(kind, scope, operation), value)
            if (latest) edit.putString(key(kind, "", "latest"), value)
            check(edit.commit()) { "Operation receipt could not be saved" }
        }
}
