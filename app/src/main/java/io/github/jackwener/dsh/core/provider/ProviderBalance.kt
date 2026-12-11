package io.github.jackwener.dsh.core.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.net.HttpURLConnection
import java.net.URL

data class ProviderBalanceAmount(
    val currency: String,
    val total: String,
    val granted: String,
    val toppedUp: String,
)

data class ProviderBalance(val available: Boolean, val amounts: List<ProviderBalanceAmount>)

enum class ProviderBalanceProblem { MissingKey, Unauthorized, Unavailable, InvalidResponse, Network }

class ProviderBalanceException(val problem: ProviderBalanceProblem) : Exception(problem.name)

fun parseDeepSeekBalance(text: String): ProviderBalance {
    val document = Json.parseToJsonElement(text) as? JsonObject ?: error("Balance response must be an object")
    val available = (document["is_available"] as? JsonPrimitive)?.booleanOrNull
        ?: error("Balance response lacks availability")
    val rows = document["balance_infos"] as? JsonArray ?: error("Balance response lacks amounts")
    require(rows.isNotEmpty() && rows.size <= 20)
    fun amount(row: JsonObject, name: String): String {
        val value = (row[name] as? JsonPrimitive)?.content ?: error("Balance amount missing")
        require(value.length <= 64)
        val decimal = value.toBigDecimalOrNull() ?: error("Invalid balance amount")
        require(decimal.scale() in -20..20 && decimal.precision() <= 40)
        return decimal.stripTrailingZeros().toPlainString()
    }
    return ProviderBalance(available, rows.map { entry ->
        val row = entry as? JsonObject ?: error("Invalid balance row")
        val currency = (row["currency"] as? JsonPrimitive)?.content ?: error("Missing currency")
        require(currency.matches(Regex("[A-Z]{3}")))
        ProviderBalanceAmount(currency, amount(row, "total_balance"), amount(row, "granted_balance"), amount(row, "topped_up_balance"))
    })
}

fun fetchDeepSeekBalance(key: String): ProviderBalance {
    val connection = URL("https://api.deepseek.com/user/balance").openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Authorization", "Bearer $key")
        when (connection.responseCode) {
            200 -> Unit
            401, 403 -> throw ProviderBalanceException(ProviderBalanceProblem.Unauthorized)
            else -> throw ProviderBalanceException(ProviderBalanceProblem.Unavailable)
        }
        val body = connection.inputStream.bufferedReader().use { input ->
            val text = StringBuilder()
            val buffer = CharArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (text.length + count > 65_536) throw ProviderBalanceException(ProviderBalanceProblem.InvalidResponse)
                text.append(buffer, 0, count)
            }
            text.toString()
        }
        return try { parseDeepSeekBalance(body) } catch (_: Exception) {
            throw ProviderBalanceException(ProviderBalanceProblem.InvalidResponse)
        }
    } catch (error: ProviderBalanceException) {
        throw error
    } catch (_: Exception) {
        throw ProviderBalanceException(ProviderBalanceProblem.Network)
    } finally {
        connection.disconnect()
    }
}
