package io.github.jackwener.dsh.feature.settings

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageButton
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import io.github.jackwener.dsh.R
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-port-xhdpi")
class QrScanActivityTest {
    @Test fun portraitFrameAndPrompt() {
        val app = RuntimeEnvironment.getApplication()
        val prompt = app.getString(R.string.remote_scan_prompt)
        val intent = qrScanOptions(prompt).createScanIntent(app)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            app.packageManager.getActivityInfo(intent.component!!, 0).screenOrientation)
        val controller = Robolectric.buildActivity(QrScanActivity::class.java, intent).create()
        try {
            val scanner = controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as DecoratedBarcodeView
            repeat(2) {
                scanner.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY))
                scanner.layout(0, 0, 720, 1440)
            }
            val side = scanner.barcodeView.framingRectSize.width
            assertEquals(side, scanner.barcodeView.framingRectSize.height)
            assertTrue(side in 480..600)
            assertEquals(prompt, scanner.statusView.text.toString())
            assertTrue(scanner.statusView.top > (1440 + side) / 2)
            val image = Bitmap.createBitmap(720, 1440, Bitmap.Config.ARGB_8888)
            image.eraseColor(0xFF637689.toInt())
            scanner.draw(Canvas(image))
            File("build/qr-portrait.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            (scanner.getChildAt(scanner.childCount - 1) as ImageButton).performClick()
            assertTrue(controller.get().isFinishing)
        } finally { controller.destroy() }
    }
}
