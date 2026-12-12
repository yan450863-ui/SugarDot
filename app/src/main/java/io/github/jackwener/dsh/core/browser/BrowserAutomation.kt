package io.github.jackwener.dsh.core.browser

import org.json.JSONObject

internal fun browserActionResult(page: JSONObject, receipt: JSONObject, action: String): JSONObject {
    if (page.optString("status") == "navigation_pending") return page.put("action", action)
        .put("receipt", receipt).put("verified", false).put("dispatched", receipt.optBoolean("dispatched"))
    val before = receipt.optJSONObject("before")
    val navigated = before != null && page.optString("url").isNotEmpty() &&
        (page.optString("url") != before.optString("url") || page.optString("documentId") != before.optString("documentId"))
    val popup = before != null && page.optInt("openPopups") > before.optInt("openPopups")
    val verified = receipt.optBoolean("verified") || navigated || popup
    val effect = when { navigated -> "navigation"; popup -> "popup"; else -> receipt.optString("effect", "dispatched_unverified") }
    val status = when {
        !receipt.optBoolean("ok", true) -> receipt.optString("status", "rejected")
        verified -> "observed"
        else -> "dispatched"
    }
    return page.put("pageStatus", page.optString("status", "ready")).put("status", status)
        .put("action", action).put("dispatched", receipt.optBoolean("dispatched"))
        .put("verified", verified).put("effect", effect).put("before", before ?: JSONObject.NULL)
        .put("after", JSONObject().put("url", page.optString("url")).put("documentId", page.optString("documentId"))
            .put("revision", page.optLong("revision")).put("viewport", page.optJSONObject("viewport") ?: JSONObject.NULL))
        .put("receipt", receipt).put("actionDispatched", receipt.optBoolean("dispatched"))
        .put("actionStatus", when { navigated -> "page_navigated"; popup -> "menu_opened"; verified -> "observed"; else -> "dispatched_unverified" })
}

internal fun browserActionTimeout(message: String, receipt: JSONObject, action: String, source: String, session: String,
                                 code: String = "browser_navigation_timeout"): JSONObject = JSONObject()
    .put("ok", false).put("status", "failed").put("code", code).put("message", message)
    .put("actionStatus", code).put("loading", false).put("verified", false).put("source", source)
    .put("action", action).put("sessionId", session).put("receipt", receipt)
    .put("dispatched", receipt.optBoolean("dispatched")).put("actionDispatched", receipt.optBoolean("dispatched"))
    .put("nextAction", "请先读取当前页面核对结果，不要重复提交。")
