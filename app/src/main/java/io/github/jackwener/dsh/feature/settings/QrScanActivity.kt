package io.github.jackwener.dsh.feature.settings

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout.LayoutParams
import android.widget.ImageButton
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.ScanOptions
import com.journeyapps.barcodescanner.Size
import io.github.jackwener.dsh.R
import kotlin.math.roundToInt

internal fun qrScanOptions(prompt: String) = ScanOptions()
    .setCaptureActivity(QrScanActivity::class.java)
    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false).setPrompt(prompt)

class QrScanActivity : CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val scanner = DecoratedBarcodeView(this)
        scanner.viewFinder.visibility = View.GONE
        val guide = object : View(this) {
            val frame = RectF()
            val mask = Path()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                val side = minOf((w * .74f).roundToInt(), (h * .60f).roundToInt(), dp(340))
                scanner.barcodeView.framingRectSize = Size(side, side)
                val x = (w - side) / 2f
                val y = (h - side) / 2f
                frame.set(x, y, x + side, y + side)
                mask.reset()
                mask.addRoundRect(frame, 22 * density, 22 * density, Path.Direction.CW)
                mask.fillType = Path.FillType.INVERSE_EVEN_ODD
                scanner.statusView.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = frame.bottom.roundToInt() + dp(22)
                    marginStart = dp(24)
                    marginEnd = dp(24)
                }
            }

            override fun onDraw(canvas: Canvas) {
                paint.style = Paint.Style.FILL
                paint.color = 0x99070C16.toInt()
                canvas.drawPath(mask, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = density
                paint.color = 0x66FFFFFF
                canvas.drawRoundRect(frame, 22 * density, 22 * density, paint)
                paint.strokeWidth = 3 * density
                paint.strokeCap = Paint.Cap.ROUND
                paint.color = Color.WHITE
                val corner = 22 * density
                canvas.save()
                repeat(4) {
                    canvas.drawArc(frame.left, frame.top, frame.left + corner * 2, frame.top + corner * 2,
                        180f, 90f, false, paint)
                    canvas.rotate(90f, frame.centerX(), frame.centerY())
                }
                canvas.restore()
            }
        }
        scanner.addView(guide, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scanner.statusView.apply {
            bringToFront()
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0x77000000) }
            setPadding(dp(16), dp(10), dp(16), dp(10))
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Color.WHITE)
        }
        scanner.addView(ImageButton(this).apply {
            setImageResource(R.drawable.dsw_close_outline)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            contentDescription = getString(R.string.close)
            setOnClickListener { finish() }
        }, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START).apply {
            marginStart = dp(16)
            topMargin = dp(48)
        })
        setContentView(scanner)
        return scanner
    }
}
