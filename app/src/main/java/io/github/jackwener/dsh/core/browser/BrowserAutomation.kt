package io.github.jackwener.dsh.core.browser

import org.json.JSONObject

internal fun browserActionResult(page: JSONObject, receipt: JSONObject, action: String): JSONObject {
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
