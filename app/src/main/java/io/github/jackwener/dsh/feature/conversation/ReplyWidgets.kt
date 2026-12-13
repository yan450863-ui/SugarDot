package io.github.jackwener.dsh.feature.conversation

import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.net.URI
import java.time.LocalDate
import java.time.LocalTime

internal val widgetKinds = setOf("calculator", "form", "sources", "map", "route", "audio")

internal data class WidgetField(
    val id: String, val label: String, val kind: String, val value: String, val unit: String = "",
    val options: List<String> = emptyList(), val min: BigDecimal = BigDecimal.ZERO,
    val step: BigDecimal = BigDecimal.ONE, val count: Int = 0, val required: Boolean = true,
) {
    fun at(index: Int) = (min + step * index.coerceIn(0,count).toBigDecimal()).plain()
    fun index(value: String) = (value.toBigDecimal() - min).divideToIntegralValue(step).toInt().coerceIn(0,count)
    fun valid(input: String): Boolean = when {
        input.isBlank() -> !required
        kind == "number" -> decimal.matches(input)
        kind == "slider" -> decimal.matches(input) && at(index(input)).toBigDecimal().compareTo(input.toBigDecimal()) == 0
        kind == "date" -> input.length == 10 && runCatching { LocalDate.parse(input).year in 1900..2200 }.getOrDefault(false)
        kind == "time" -> input.length == 5 && runCatching { LocalTime.parse(input) }.isSuccess
        kind == "single" -> input in options
        kind == "multi" -> input.split('\n').all { it in options }
        else -> input.length <= 240
    }
    fun describe(input: String) = "$label  ${input.replace("\n", "、").ifBlank { "未填写" }}${if (input.isNotBlank()) unit else ""}"
}

internal data class WidgetStep(val title: String, val fields: List<WidgetField>)
internal data class WidgetLink(val label: String, val detail: String, val url: String, val host: String)
internal data class WidgetPlace(val label: String, val detail: String, val lat: Double?, val lon: Double?)
internal sealed class ReplyWidget(val title: String, val fallback: String) {
    class Form(title: String, fallback: String, val steps: List<WidgetStep>, val formula: String?, val unit: String,
        val resultLabel: String, val precision: Int) : ReplyWidget(title,fallback) {
        val fields = steps.flatMap { it.fields }
        val initial = fields.map { it.value }
        fun compute(values: List<String>): String? {
            val expression = formula ?: return null
            if (values.size != fields.size || fields.indices.any { !fields[it].valid(values[it]) }) return null
            return runCatching {
                Arithmetic(expression, fields.indices.associate { fields[it].id to values[it].toBigDecimal() })
                    .evaluate().setScale(precision, RoundingMode.HALF_UP).plain() + unit
            }.getOrNull()
        }
        fun summary(values: List<String>) = buildString {
            append(title)
            fields.forEachIndexed { i, field -> appendLine(); append(field.describe(values[i])) }
            compute(values)?.let { appendLine(); append("$resultLabel  $it") }
        }
    }
    class Sources(title: String, fallback: String, val links: List<WidgetLink>) : ReplyWidget(title,fallback)
    class Route(title: String, fallback: String, val places: List<WidgetPlace>) : ReplyWidget(title,fallback)
    class Audio(title: String, fallback: String, val path: String?) : ReplyWidget(title,fallback)

    fun plainText(): String = when (this) {
        is Form -> summary(initial) + (formula?.let { "\n计算式  $it\n" + fields.joinToString("，") { f -> "${f.id} = ${f.label}" } }
            ?: fields.filter { it.options.isNotEmpty() }.joinToString("") { "\n${it.label}可选  ${it.options.joinToString("、")}" })
        is Sources -> title + links.joinToString("") { "\n${it.label}  ${it.detail}\n${it.url}" }
        is Route -> title + places.mapIndexed { i, p -> "\n${i+1}. ${p.label}  ${p.detail}" + if (p.lat != null) " (${p.lat}, ${p.lon})" else "" }.joinToString("")
        is Audio -> listOfNotNull(title, path).joinToString("\n")
    }.let { text -> if (fallback.isBlank() || fallback in text) text else "$text\n$fallback" }
}

private val decimal = Regex("-?(?:[0-9]{1,12})(?:\\.[0-9]{1,6})?")
private fun BigDecimal.plain() = stripTrailingZeros().toPlainString()

/** A small decimal grammar. No scripts, calls, implicit multiplication or exponent expansion. */
private class Arithmetic(val source: String, val inputs: Map<String,BigDecimal>, val checkOnly: Boolean = false) {
    private var pos = 0
    private val mc = MathContext.DECIMAL128
    private fun take(ch: Char): Boolean {
        while (source.getOrNull(pos) == ' ') pos++
        if (source.getOrNull(pos) != ch) return false
        pos++
        return true
    }
    fun evaluate(): BigDecimal {
        val result = sum(0)
        require(pos == source.length && result.abs() <= BigDecimal("1e24"))
        return result
    }
    private fun sum(depth: Int): BigDecimal {
        var value = product(depth)
        while (true) value = when {
            take('+') -> value.add(product(depth),mc)
            take('-') -> value.subtract(product(depth),mc)
            else -> return value
        }
    }
    private fun product(depth: Int): BigDecimal {
        var value = atom(depth)
        while (true) value = when {
            take('*') -> value.multiply(atom(depth),mc)
            take('/') -> atom(depth).let { if (checkOnly) BigDecimal.ONE else value.divide(it, mc) }
            else -> return value
        }
    }
    private fun atom(depth: Int): BigDecimal {
        require(depth < 16)
        if (take('-')) return atom(depth + 1).negate()
        if (take('(')) return sum(depth + 1).also { require(take(')')) }
        val start = pos
        while (pos < source.length && (source[pos].isLetterOrDigit() || source[pos] in "_.")) pos++
        val word = source.substring(start,pos)
        return inputs[word] ?: word.also { require(decimal.matches(it)) }.toBigDecimal()
    }
}

private fun JsonObject.word(key: String, length: Int, default: String? = null): String {
    if (!containsKey(key)) return requireNotNull(default)
    return getValue(key).jsonPrimitive.let { require(it.isString); it.content.trim() }.also {
        require(it.length in 1..length && it.none { c -> c.isISOControl() })
    }
}
private fun JsonObject.number(key: String, default: String? = null): BigDecimal {
    val raw = get(key)?.jsonPrimitive?.content ?: requireNotNull(default)
    require(decimal.matches(raw))
    return raw.toBigDecimal()
}
private fun JsonObject.rows(key: String, range: IntRange) = getValue(key).jsonArray.also { require(it.size in range) }

private fun parseField(obj: JsonObject, calc: Boolean, index: Int): WidgetField {
    val id = obj.word("id",24,"f$index")
    require(Regex("[A-Za-z][A-Za-z0-9_]{0,23}").matches(id))
    val kind = obj.word("type",16,if (calc) "slider" else "text")
    require(kind in if (calc) listOf("number","slider") else listOf("number","slider","text","date","time","single","multi"))
    val label = obj.word("label",48)
    val unit = obj.word("unit",12,"")
    val required = calc || obj["required"]?.jsonPrimitive?.boolean != false
    if (kind == "slider") {
        val a = obj.number("min","0")
        val b = obj.number("max")
        val step = obj.number("step","1")
        require(b > a && step.signum() > 0)
        val count = (b-a).divide(step).intValueExact().also { require(it in 1..10000) }
        val value = obj.number("value",a.plain()).plain()
        return WidgetField(id,label,kind,value,unit,min = a,step = step,count = count).also { require(it.valid(value)) }
    }
    val options = if (kind in listOf("single","multi")) obj.rows("options",2..12).map {
        it.jsonPrimitive.let { option -> require(option.isString); option.content.trim() }.also { s -> require(s.length in 1..48 && s.none(Char::isISOControl)) }
    } else emptyList()
    require(options.distinct().size == options.size)
    val value = when {
        "value" !in obj && !calc -> ""
        kind == "number" -> obj.number("value").plain()
        kind == "multi" -> obj.rows("value",0..options.size).map { it.jsonPrimitive.content }.distinct().joinToString("\n")
        else -> obj.word("value",240)
    }
    return WidgetField(id,label,kind,value,unit,options,required = required).also { require(value.isEmpty() || it.valid(value)) }
}

internal fun parseWidget(data: JsonObject, type: String, fallback: String?): ReplyWidget? = runCatching {
    val title = data.word("title",72)
    val summary = fallback ?: title
    require(data.keys.none { it in listOf("script","action","submit","onSubmit","tool","approval","html") })
    when (type) {
        "form", "calculator" -> {
            val calc = type == "calculator"
            var n = 0
            fun step(o: JsonObject, heading: String) = WidgetStep(heading,o.rows("fields",1..8).map { parseField(it.jsonObject,calc,++n) })
            val steps = if (!calc && "steps" in data) data.rows("steps",1..6).map { step(it.jsonObject,it.jsonObject.word("title",48)) }
                else listOf(step(data,""))
            require(n <= 16)
            val fields = steps.flatMap { it.fields }
            require(fields.distinctBy { it.id }.size == n)
            val formula = if (calc) data.word("formula",180) else null
            if (formula != null) Arithmetic(formula, fields.associate { it.id to BigDecimal.ONE },true).evaluate()
            ReplyWidget.Form(title,summary,steps,formula,data.word("unit",12,""),data.word("resultLabel",32,"估算结果"),
                data.number("precision","2").intValueExact().also { require(it in 0..6) })
        }
        "sources" -> ReplyWidget.Sources(title,summary,data.rows("items",1..10).map { raw ->
            val o = raw.jsonObject
            val url = o.word("url",2048)
            val uri = URI(url)
            require(uri.scheme == "https" && uri.userInfo == null && !uri.host.isNullOrBlank() && uri.port in setOf(-1,443))
            WidgetLink(o.word("title",120),o.word("detail",320,""),url,uri.host)
        })
        "map", "route" -> ReplyWidget.Route(title,summary,data.rows("items",(if (type == "route") 2 else 1)..10).map { raw ->
            val o = raw.jsonObject
            val lat = o["lat"]?.jsonPrimitive?.double
            val lon = o["lon"]?.jsonPrimitive?.double
            require((lat == null && lon == null) || (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0))
            WidgetPlace(o.word("label",72),o.word("detail",240,""),lat,lon)
        })
        "audio" -> {
            require("url" !in data)
            val path = data["path"]?.let { data.word("path",512) }
            if (path != null) require(path.split('/').none { it == ".." } && path.none { it in ":\\" } && !path.startsWith("/"))
            ReplyWidget.Audio(title,summary,path)
        }
        else -> null
    }
}.getOrNull()
