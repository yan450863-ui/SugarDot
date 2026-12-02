package io.github.jackwener.dsh.core.provider

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.net.HttpURLConnection
import java.net.URI

@Serializable
enum class BalanceMethod { Automatic, Magpie, Manual }

@Serializable
data class BalanceRule(
    val method: BalanceMethod = BalanceMethod.Automatic,
    val url: String = "",
    val field: String = "",
    val unit: String = "",
    val multiplier: String = "1",
    val separateKey: Boolean = false,
) {
    fun validated(baseUrl: String): BalanceRule {
        if (method != BalanceMethod.Manual) return this
        val target = balanceUri(url.trim()) ?: throw BalanceQueryException(BalanceFailure.InvalidRule)
        if (!separateKey && !sameBalanceOrigin(balanceUri(baseUrl), target)) {
            throw BalanceQueryException(BalanceFailure.SeparateKeyRequired)
        }
        val field = field.trim().removePrefix("$.")
        val factor = balanceNumber(multiplier.trim())
        val unit = unit.trim()
        if (field.length !in 1..160 || !field.split('.').all { it.matches(balanceFieldSegment) } ||
            factor == null || factor.signum() <= 0 || unit.length > 16 || unit.any(Char::isISOControl)) {
            throw BalanceQueryException(BalanceFailure.InvalidRule)
        }
        return copy(url = target.toString(), field = field, unit = unit, multiplier = factor.toPlainString())
    }
}

private val balanceFieldSegment = Regex("[A-Za-z0-9_-]+")

enum class BalanceFailure { MissingKey, SeparateKeyRequired, NotRecognized, Unauthorized, RateLimited, Network, InvalidResponse, InvalidRule, Unavailable }

class BalanceQueryException(val reason: BalanceFailure) : Exception(reason.name)

enum class BalanceSource { NewApi, Sub2Api, Magpie, Manual }
enum class BalanceType { Wallet, Key, AccountQuota, Subscription, Manual }

data class BalanceReading(
    val type: BalanceType,
    val amount: String,
    val unit: String = "",
    val period: String? = null,
)

data class BalanceResult(
    val source: BalanceSource,
    val readings: List<BalanceReading> = emptyList(),
    val unlimited: Boolean = false,
    val planName: String? = null,
)

data class BalanceSnapshot(val result: BalanceResult, val checkedAt: Long)

private fun balanceUri(value: String): URI? {
    if (value.length > 2048) return null
    val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
    if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.rawFragment != null ||
        (uri.port != -1 && uri.port !in 1..65535)) return null
    if (uri.scheme.equals("https", true)) return uri
    if (!uri.scheme.equals("http", true)) return null
    val host = uri.host.lowercase().removePrefix("[").removeSuffix("]")
    if (host == "localhost" || host == "::1" || host.endsWith(".local")) return uri
    val ipv4 = host.split('.').map { it.toIntOrNull() ?: -1 }
    if (ipv4.size == 4 && ipv4.all { it in 0..255 } &&
        (ipv4[0] == 10 || ipv4[0] == 127 || ipv4[0] == 172 && ipv4[1] in 16..31 || ipv4[0] == 192 && ipv4[1] == 168)) return uri
    return null
}

private fun sameBalanceOrigin(first: URI?, second: URI): Boolean {
    if (first == null || !first.scheme.equals(second.scheme, true) || !first.host.equals(second.host, true)) return false
    fun port(uri: URI) = uri.port.takeIf { it != -1 } ?: if (uri.scheme.equals("https", true)) 443 else 80
    return port(first) == port(second)
}

private fun URI.balancePath(path: String) = URI(scheme, null, host, port, path, null, null)

private fun balanceNumber(text: String): BigDecimal? = text.takeIf { it.length <= 64 }?.toBigDecimalOrNull()
    ?.takeIf { it.precision() <= 40 && it.scale() in -20..20 }
private fun BigDecimal.asBalanceText() = stripTrailingZeros().toPlainString()
private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.array(key: String) = this[key] as? JsonArray
private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.amount(key: String) = text(key)?.let(::balanceNumber)
private fun balanceJson(body: String) = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()

private fun parseSub2Api(json: JsonObject): BalanceResult? {
    val mode = json.text("mode")
    if (json.bool("isValid") == null) return null
    val unit = json.text("unit")?.takeIf { it.matches(Regex("[A-Z]{3}")) } ?: "USD"
    val readings = mutableListOf<BalanceReading>()
    val plan = json.text("planName")?.filterNot(Char::isISOControl)?.take(80)?.takeIf(String::isNotBlank)
    when (mode) {
        "quota_limited" -> {
            (json.obj("quota")?.amount("remaining") ?: json.amount("remaining"))?.let {
                readings += BalanceReading(BalanceType.Key, it.asBalanceText(), unit)
            }
            json.array("rate_limits").orEmpty().take(8).filterIsInstance<JsonObject>().forEach { window ->
                val period = window.text("window")?.takeIf { it in setOf("5h", "1d", "7d") } ?: return@forEach
                val remaining = window.amount("remaining") ?: return@forEach
                readings += BalanceReading(BalanceType.Key, remaining.asBalanceText(), unit, period)
            }
            if (readings.isEmpty()) return null
        }
        "unrestricted" -> {
            val wallet = json.amount("balance")
            if (wallet != null) {
                readings += BalanceReading(BalanceType.Wallet, wallet.asBalanceText(), unit)
                return BalanceResult(BalanceSource.Sub2Api, readings)
            }
            val subscription = json.obj("subscription")
            if (plan == null && subscription == null) return null
            json.amount("remaining")?.let { readings += BalanceReading(BalanceType.Subscription, it.asBalanceText(), unit) }
            listOf("daily" to "1d", "weekly" to "7d", "monthly" to "30d").forEach { (name, period) ->
                val limit = subscription?.amount("${name}_limit_usd")?.takeIf { it.signum() > 0 } ?: return@forEach
                val used = subscription?.amount("${name}_usage_usd") ?: return@forEach
                readings += BalanceReading(BalanceType.Subscription, (limit - used).max(BigDecimal.ZERO).asBalanceText(), unit, period)
            }
        }
        else -> return null
    }
    return BalanceResult(BalanceSource.Sub2Api, readings, planName = plan)
}

private fun parseNewApi(json: JsonObject, status: () -> JsonObject?): BalanceResult? {
    val data = json.obj("data")?.takeIf { it.text("object") == "token_usage" } ?: return null
    val unlimited = data.bool("unlimited_quota") ?: return null
    val value = if (unlimited) data.obj("user_quota")?.amount("total_available") else data.amount("total_available")
    if (value == null) return if (unlimited) BalanceResult(BalanceSource.NewApi, unlimited = true) else null
    val type = if (unlimited) BalanceType.AccountQuota else BalanceType.Key
    val units = status()?.obj("data")
    val divisor = units?.amount("quota_per_unit")?.takeIf { it.signum() > 0 }
    val display = units?.text("quota_display_type") ?: units?.bool("display_in_currency")?.let { if (it) "USD" else "TOKENS" }
    val base = divisor?.let { value.divide(it, MathContext.DECIMAL64) }
    val reading = when (display) {
        "USD" -> base?.let { BalanceReading(type, it.asBalanceText(), "USD") }
        "CNY" -> units?.amount("usd_exchange_rate")?.takeIf { it.signum() > 0 }?.let { rate ->
            base?.let { BalanceReading(type, (it * rate).asBalanceText(), "CNY") }
        }
        "CUSTOM" -> {
            val symbol = units?.text("custom_currency_symbol")?.takeIf { it.length in 1..16 && it.none(Char::isISOControl) }
            val rate = units?.amount("custom_currency_exchange_rate")?.takeIf { it.signum() > 0 }
            if (symbol != null && rate != null && base != null) BalanceReading(type, (base * rate).asBalanceText(), symbol) else null
        }
        else -> null
    } ?: BalanceReading(type, value.asBalanceText())
    return BalanceResult(BalanceSource.NewApi, listOf(reading), unlimited = unlimited)
}

private fun parseMagpie(json: JsonObject): BalanceResult? {
    if (json.text("key").isNullOrBlank()) return null
    if (json.bool("limited") == false) return BalanceResult(BalanceSource.Magpie, unlimited = true)
    if (json.bool("limited") != true) return null
    val limits = json.array("limits").orEmpty().take(10).filterIsInstance<JsonObject>()
        .ifEmpty { listOfNotNull(json.obj("limit")) }
    val readings = limits.flatMap { limit ->
        val period = limit.text("period")?.takeIf { it.matches(balanceFieldSegment) }?.take(24)
        listOfNotNull(
            limit.amount("tokensLeft")?.takeIf { (limit.amount("tokenLimit")?.signum() ?: 0) > 0 }
                ?.let { BalanceReading(BalanceType.Key, it.asBalanceText(), "tokens", period) },
            limit.amount("costLeft")?.takeIf { (limit.amount("costLimit")?.signum() ?: 0) > 0 }
                ?.let { BalanceReading(BalanceType.Key, it.asBalanceText(), "USD", period) },
        )
    }
    return readings.takeIf { it.isNotEmpty() }?.let { BalanceResult(BalanceSource.Magpie, it) }
}

internal data class BalanceResponse(val status: Int, val body: String = "", val location: String? = null)
internal fun interface BalanceTransport { fun get(uri: URI, key: String?): BalanceResponse }

internal class ProviderBalanceRouter(private val transport: BalanceTransport = BalanceTransport(::balanceGet)) {
    fun query(baseUrl: String, rule: BalanceRule, key: String, firstChoice: BalanceSource? = null): BalanceResult {
        if (key.isBlank()) throw BalanceQueryException(BalanceFailure.MissingKey)
        val validated = rule.validated(baseUrl)
        return when (validated.method) {
            BalanceMethod.Automatic -> identify(balanceUri(baseUrl) ?: throw BalanceQueryException(BalanceFailure.InvalidRule), key, firstChoice)
            BalanceMethod.Magpie -> {
                val uri = balanceUri(baseUrl) ?: throw BalanceQueryException(BalanceFailure.InvalidRule)
                val json = read(uri.balancePath("/v1/magpie/limit"), key)
                parseMagpie(json) ?: throw BalanceQueryException(BalanceFailure.InvalidResponse)
            }
            BalanceMethod.Manual -> {
                val json = read(URI(validated.url), key)
                val element = validated.field.split('.').fold<String, JsonElement?>(json) { current, name ->
                    when (current) {
                        is JsonObject -> current[name]
                        is JsonArray -> name.toIntOrNull()?.let(current::getOrNull)
                        else -> null
                    }
                }
                val amount = (element as? JsonPrimitive)?.contentOrNull?.let(::balanceNumber)
                    ?: throw BalanceQueryException(BalanceFailure.InvalidResponse)
                val value = amount * validated.multiplier.toBigDecimal()
                BalanceResult(BalanceSource.Manual, listOf(BalanceReading(BalanceType.Manual, value.asBalanceText(), validated.unit)))
            }
        }
    }

    private fun identify(origin: URI, key: String, firstChoice: BalanceSource?): BalanceResult {
        val supported = listOf(BalanceSource.Sub2Api, BalanceSource.NewApi)
        val sources = if (firstChoice in supported) supported.sortedBy { if (it == firstChoice) 0 else 1 } else supported
        val problems = mutableSetOf<BalanceFailure>()
        for (source in sources) {
            try {
                val result = if (source == BalanceSource.Sub2Api) {
                    parseSub2Api(read(origin.balancePath("/v1" + "/usage"), key))
                } else {
                    val json = read(origin.balancePath("/api/usage/token"), key, allowTrailingSlash = true)
                    parseNewApi(json) { runCatching { read(origin.balancePath("/api/status"), null) }.getOrNull() }
                }
                if (result != null) return result
            } catch (error: BalanceQueryException) {
                problems += error.reason
                if (error.reason == BalanceFailure.RateLimited) throw error
            }
        }
        val priority = listOf(BalanceFailure.Unauthorized, BalanceFailure.Network, BalanceFailure.Unavailable)
        throw BalanceQueryException(priority.firstOrNull(problems::contains) ?: BalanceFailure.NotRecognized)
    }

    private fun read(uri: URI, key: String?, allowTrailingSlash: Boolean = false): JsonObject {
        var response = transport.get(uri, key)
        // Some New API deployments redirect to the same route with a trailing slash.
        if (allowTrailingSlash && response.status in setOf(301, 302, 307, 308)) {
            val slash = uri.balancePath(uri.path + "/")
            val target = response.location?.let { runCatching { uri.resolve(it) }.getOrNull() }
            if (target == slash) response = transport.get(slash, key)
        }
        when (response.status) {
            in 200..299 -> return balanceJson(response.body) ?: throw BalanceQueryException(BalanceFailure.InvalidResponse)
            401, 403 -> throw BalanceQueryException(BalanceFailure.Unauthorized)
            404, 405 -> throw BalanceQueryException(BalanceFailure.NotRecognized)
            429 -> throw BalanceQueryException(BalanceFailure.RateLimited)
            else -> throw BalanceQueryException(BalanceFailure.Unavailable)
        }
    }
}

private fun balanceGet(uri: URI, key: String?): BalanceResponse {
    val connection = uri.toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 7_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("Accept", "application/json")
        if (key != null) connection.setRequestProperty("Authorization", "Bearer $key")
        val status = connection.responseCode
        if (status !in 200..299) return BalanceResponse(status, location = connection.getHeaderField("Location"))
        val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
            val result = StringBuilder()
            val buffer = CharArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (result.length + count > 262_144) throw BalanceQueryException(BalanceFailure.InvalidResponse)
                result.append(buffer, 0, count)
            }
            result.toString()
        }
        return BalanceResponse(status, text)
    } catch (_: IOException) {
        throw BalanceQueryException(BalanceFailure.Network)
    } finally {
        connection.disconnect()
    }
}
