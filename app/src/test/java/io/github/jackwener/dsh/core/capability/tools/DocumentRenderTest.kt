package io.github.jackwener.dsh.core.capability.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.rendering.PDFRenderer
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Content
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.platform.ShellAccess
import io.github.jackwener.dsh.core.platform.ShizukuShell
import io.github.jackwener.dsh.core.platform.adb.LocalAdb
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.feature.sessiondetails.PagePreview
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocumentRenderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun ToolResult.images() = content.filterIsInstance<Content.Image>().map {
        assertEquals("image/jpeg", it.mimeType)
        val bytes = Base64.decode(it.base64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    @Test fun workspaceSvgReturnsImageOrSourceWithoutSharedStorage() = runBlocking {
        val repo = WorkspaceRepository(app)
        val call = CallContext("doc-test", "read", false, viaEngine = true)
        val file = File(repo.ensure(call.sessionId).rootPath, "chart.svg")
        file.writeText("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 80 40"><rect width="40" height="40" fill="#008800"/></svg>""")
        val shell = DeviceShell(ShizukuShell(app, ShellAccess(app)), LocalAdb(app))
        val read = FileTools(app, shell, repo).tools.single { it.name == "file_read" }
        suspend fun invoke(render: Boolean) = read.invoke(buildJsonObject {
            put("path", file.name)
            put("workspace", true)
            put("render", render)
        }, call)
        assertTrue((invoke(false).content.single() as Content.Text).text.contains("<rect"))
        val image = invoke(true).images().single()
        assertTrue(Color.green(image.getPixel(10, 10)) in 126..146)
        assertTrue(Color.red(image.getPixel(800, 10)) > 245)
        file.writeText("<svg/>")
        assertTrue((invoke(true).content.single() as Content.Text).text.contains("layout unverified"))
    }

    @Test fun deckUsesPresentationOrderAndDrawsTextShapesAndMedia() {
        val file = File(app.cacheDir, "deck.pptx")
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        ZipOutputStream(file.outputStream()).use { zip ->
            fun part(path: String, xml: String) {
                zip.putNextEntry(ZipEntry("ppt/$path"))
                zip.write(xml.toByteArray())
                zip.closeEntry()
            }
            part("presentation.xml", """<p:presentation xmlns:p="urn:p" xmlns:r="$rel"><p:sldIdLst><p:sldId r:id="r2"/><p:sldId r:id="r1"/></p:sldIdLst><p:sldSz cx="12800000" cy="7200000"/></p:presentation>""")
            part("_rels/presentation.xml.rels", """<Relationships><Relationship Id="r1" Target="slides/slide1.xml"/><Relationship Id="r2" Target="slides/slide2.xml"/></Relationships>""")
            part("slides/_rels/slide2.xml.rels", """<Relationships><Relationship Id="pic" Target="../media/icon.png"/></Relationships>""")
            zip.putNextEntry(ZipEntry("ppt/media/icon.png"))
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.PNG, 100, zip)
            zip.closeEntry()
            part("slides/slide2.xml", """<p:sld xmlns:p="urn:p" xmlns:a="urn:a" xmlns:r="$rel"><p:cSld>
                <p:bg><p:bgPr><a:solidFill><a:srgbClr val="00FF00"/></a:solidFill></p:bgPr></p:bg>
                <p:spTree><p:sp><p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="6000000" cy="2000000"/></a:xfrm>
                <a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></p:spPr>
                <p:txBody><a:p><a:r><a:rPr sz="4000"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>Hello</a:t></a:r></a:p></p:txBody></p:sp>
                <p:pic><p:blipFill><a:blip r:embed="pic"/></p:blipFill><p:spPr><a:xfrm><a:off x="8000000" y="0"/><a:ext cx="2000000" cy="2000000"/></a:xfrm></p:spPr></p:pic>
                </p:spTree></p:cSld></p:sld>""")
        }
        val image = renderDocument(file, 1, 1).images().single()
        assertEquals(1280, image.width)
        assertEquals(720, image.height)
        assertTrue(Color.green(image.getPixel(40, 400)) > 245)
        assertTrue(Color.red(image.getPixel(200, 100)) > 245)
        assertTrue(Color.blue(image.getPixel(900, 100)) > 245)
        assertTrue((0..90).any { y -> (0..180).any { x -> Color.green(image.getPixel(x, y)) > 225 } })
    }

    @Test fun pdfStartsAtSelectedPageAndLimitsBatch() {
        val file = File(app.cacheDir, "pages.pdf")
        PDFBoxResourceLoader.init(app)
        PDDocument().use { doc ->
            for (i in 1..5) {
                val page = PDPage(PDRectangle(320f, 160f))
                doc.addPage(page)
                PDPageContentStream(doc, page).use { stream ->
                    if (i == 2) stream.setNonStrokingColor(0f, 0f, 1f) else stream.setNonStrokingColor(1f, 0f, 0f)
                    stream.addRect(0f, 0f, 320f, 160f)
                    stream.fill()
                }
            }
            doc.save(file)
        }
        // Robolectric lacks Android's native descriptor transfer to PdfRenderer on Windows.
        val images = renderDocument(file, 2, 5, pdfPage = { source, index, _ ->
            PDDocument.load(source).use { pdf -> PagePreview(PDFRenderer(pdf).renderImage(index), pdf.numberOfPages) }
        }).images()
        assertEquals(3, images.size)
        assertTrue(Color.blue(images.first().getPixel(20, 20)) > 245)
        assertTrue(Color.red(images.last().getPixel(20, 20)) > 245)
    }
}
