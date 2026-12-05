package io.github.jackwener.dsh.core.engine

internal const val DEEPSEEK_API_ROUTE = "deepseek-official"
internal const val DEEPSEEK_ACCOUNT_ROUTE = "deepseek-account"

/** Explicit settings never spend from the other credential. "auto" is for existing installations. */
internal fun officialDeepSeekRoute(auth: String, hasKey: Boolean, signedIn: Boolean): String? = when (auth) {
    "key" -> DEEPSEEK_API_ROUTE.takeIf { hasKey }
    "account" -> DEEPSEEK_ACCOUNT_ROUTE.takeIf { signedIn }
    "auto" -> when {
        hasKey -> DEEPSEEK_API_ROUTE
        signedIn -> DEEPSEEK_ACCOUNT_ROUTE
        else -> null
    }
    else -> null
}
