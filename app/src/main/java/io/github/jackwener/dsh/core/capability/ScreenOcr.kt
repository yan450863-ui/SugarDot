package io.github.jackwener.dsh.core.capability

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One recognized line with its centre in screen pixels (tappable as `t<n>`). */
data class OcrElement(val text: String, val bounds: android.graphics.Rect)
data class OcrLine(
    val text: String,
    val x: Int,
    val y: Int,
    val bounds: android.graphics.Rect,
    val elements: List<OcrElement> = emptyList(),
)

/**
 * On-device text recognition (ML Kit, bundled Chinese model, which also reads Latin script) for
 * screens whose accessibility tree has little text: custom-drawn UIs, Flutter, games, opaque WebViews.
 */
@Singleton
class ScreenOcr @Inject constructor() {
    /** Lines top to bottom, then left to right. [bitmap] is in screen pixels. */
    suspend fun read(bitmap: Bitmap): List<OcrLine> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = suspendCancellableCoroutine { cont ->
            sharedRecognizer.process(image)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
        }
        return result.textBlocks.flatMap { it.lines }.mapNotNull { l ->
            val box = l.boundingBox ?: return@mapNotNull null
            l.text.trim().takeIf { it.isNotEmpty() }?.let { text ->
                val elements = l.elements.flatMap { element ->
                    // Use real glyph positions when an OCR word includes both a label and a value.
                    val symbols = element.symbols
                    if (symbols.size > 1 && symbols.all { it.boundingBox?.isEmpty == false } &&
                        symbols.joinToString("") { it.text } == element.text
                    ) {
                        symbols.map { OcrElement(it.text, android.graphics.Rect(it.boundingBox)) }
                    } else {
                        listOfNotNull(element.boundingBox?.let { OcrElement(element.text, android.graphics.Rect(it)) })
                    }
                }
                OcrLine(text, box.centerX(), box.centerY(), android.graphics.Rect(box), elements)
            }
        }.sortedWith(compareBy({ it.y / ROW_PX }, { it.x }))
    }

    companion object {
        private val sharedRecognizer by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
        /** Lines whose centres are this close vertically count as one row when sorting. */
        private const val ROW_PX = 24

        /** Fewer readable elements than this: the tree is not enough, recognize the screenshot too. */
        const val SPARSE = 4

        private val phonePattern = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
        private val idLabel = Regex(
            """(?:订单号?|编号|工单号?|运单号|流水号|快递单号|金额|数量|版本号?|价格|\b(?:order|user)[_ -]?id\b|\b(?:id|uid|order)\b)["']?\s*(?:是|为|[:：=#])?\s*["']?$""",
            RegexOption.IGNORE_CASE,
        )
        private val identityPattern = Regex("""(?<!\d)[1-9]\d{5}(?:18|19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?!\d)""")
        private val identityWeights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
        private val cardPattern = Regex("""(?<!\d)[3-6]\d{14,18}(?!\d)""")
        private val amountSuffix = Regex("""^\s*(?:元|件|个|次|条|万|亿|%|[.]\d)""")
        private val currencyPrefix = Regex("""[¥￥$€£]\s*$""")
        private val jsonPrefix = Regex("""(?:"\s*:|\[|,)\s*$""")
        private val jsonSuffix = Regex("""^\s*[,}\]]""")
        private val numberPatterns = listOf(phonePattern, identityPattern, cardPattern)
        private val codePattern = Regex(
            "(?:验证码|校验码|动态码|短信码|一次性密码|verification\\s*code|one[- ]?time\\s*password)[\\s:：#-]{0,8}(\\d{4,8})(?!\\d)",
            RegexOption.IGNORE_CASE,
        )
        private val emailPattern = Regex("[A-Za-z0-9._%+-]+\\s*@\\s*(?:[A-Za-z0-9-]+\\s*\\.\\s*)+[A-Za-z]{2,}")

        fun sensitiveSpans(text: String): List<IntRange> {
            // Keep spaces between a mailbox and adjacent words. Only numbers need de-spacing.
            val found = emailPattern.findAll(text).map { it.range }.toMutableSet()
            if (text.none { it.isDigit() }) return found.toList()
            val compactMap = IntArray(text.length)
            val compact = buildString {
                text.forEachIndexed { index, char ->
                    if (!char.isWhitespace() && char != '-') {
                        compactMap[length] = index
                        append(char)
                    }
                }
            }
            fun original(span: IntRange) = compactMap[span.first]..compactMap[span.last]
            for (pattern in numberPatterns) {
                fun addNumber(value: String, range: IntRange) {
                    val before = text.take(range.first)
                    val after = text.drop(range.last + 1)
                    if (idLabel.containsMatchIn(before) || currencyPrefix.containsMatchIn(before) || amountSuffix.containsMatchIn(after)) return
                    if (jsonPrefix.containsMatchIn(before) && jsonSuffix.containsMatchIn(after)) return
                    if (before.lastOrNull()?.let { it.lowercaseChar() in 'a'..'z' } == true || after.firstOrNull()?.let { it.lowercaseChar() in 'a'..'z' } == true) return
                    if (before.endsWith('.') && before.getOrNull(before.length - 2)?.isDigit() == true) return
                    if (pattern == identityPattern) {
                        val sum = identityWeights.indices.sumOf { value[it].digitToInt() * identityWeights[it] }
                        if (value.last().uppercaseChar() != "10X98765432"[sum % 11]) return
                    } else if (pattern == cardPattern) {
                        val sum = value.indices.sumOf { i ->
                            val digit = value[value.lastIndex - i].digitToInt() * (1 + i % 2)
                            if (digit > 9) digit - 9 else digit
                        }
                        if (sum % 10 != 0) return
                    }
                    found += range
                }
                pattern.findAll(text).forEach { addNumber(it.value, it.range) }
                if (compact != text) pattern.findAll(compact).forEach { addNumber(it.value, original(it.range)) }
            }
            codePattern.findAll(text).forEach { found += it.groups[1]!!.range }
            if (compact != text) codePattern.findAll(compact).forEach { found += original(it.groups[1]!!.range) }
            return found.sortedBy { it.first }
        }

        fun sensitive(lines: List<OcrLine>): List<OcrLine> = lines.filter { sensitiveSpans(it.text).isNotEmpty() }

        fun render(lines: List<OcrLine>): String = lines.withIndex().joinToString("") { (i, l) -> "[t${i + 1}] \"${l.text}\" @${l.x},${l.y}\n" }
    }
}
