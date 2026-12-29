package io.github.jackwener.dsh.feature.sessiondetails

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.jackwener.dsh.feature.conversation.ImageGallery
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.BtnSize
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.imageZoom
import io.github.jackwener.dsh.core.designsystem.highlightedCode
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@Composable
internal fun PreviewSourceText(text: String, wrap: Boolean, horizontal: androidx.compose.foundation.ScrollState = rememberScrollState(), tag: String = "") {
    val modifier = Modifier.fillMaxWidth().then(if (wrap) Modifier else Modifier.horizontalScroll(horizontal))
    val dark = Dsh.colors.isDark
    val styled by produceState(AnnotatedString(text), text, tag, dark) {
        value = AnnotatedString(text)
        if (tag.lowercase() in previewTextExtensions && tag.lowercase() !in setOf("txt", "log", "csv", "tsv", "md", "markdown", "mdown"))
            value = withContext(Dispatchers.Default) { highlightedCode(text, tag, dark) }
    }
    SelectionContainer {
        Text(styled, modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = DshType.mono12,
            color = Dsh.colors.labelPrimary, softWrap = wrap)
    }
}

@Composable
internal fun PreviewMarkdown(text: String) {
    val opener = LocalUriHandler.current
    val webOnly = remember(opener) { object : UriHandler {
        override fun openUri(uri: String) { previewWebLink(uri)?.let { runCatching { opener.openUri(it) } } }
    } }
    CompositionLocalProvider(LocalUriHandler provides webOnly) {
        SelectionContainer {
            DshMarkdown(text, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), offlinePreview = true)
        }
    }
}

@Composable
internal fun PreviewRaster(file: File, isChangedAt: Long) {
    val rendered by produceState<Result<ImageBitmap>?>(null, file, isChangedAt) {
        value = null
        try {
            value = Result.success(withContext(Dispatchers.IO) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val w = info.size.width.coerceAtLeast(1)
                    val h = info.size.height.coerceAtLeast(1)
                    val factor = (2048f / maxOf(w, h)).coerceAtMost(1f)
                    if (factor < 1f) decoder.setTargetSize((w * factor).roundToInt().coerceAtLeast(1), (h * factor).roundToInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            value = Result.failure(failure)
        }
    }
    val image = rendered?.getOrNull()
    when {
        image != null -> {
            var gallery by remember(image) { mutableStateOf(false) }
            Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
                Image(image, stringResource(R.string.file_preview_zoom), Modifier.fillMaxSize()
                    .imageZoom(file to isChangedAt, image.width.toFloat() / image.height), contentScale = ContentScale.Fit)
                DButton("标注与识别", { gallery = true }, Modifier.align(Alignment.BottomEnd).padding(14.dp), size = BtnSize.Sm)
            }
            if (gallery) ImageGallery(1, 0, { image.asAndroidBitmap() }, { gallery = false })
        }
        rendered == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Text(stringResource(R.string.file_preview_image_unavailable), Modifier.padding(12.dp), style = DshType.xs13)
    }
}

@Composable
internal fun WidthFittedPreviewImage(image: ImageBitmap, contentDescription: String? = null, onExpand: () -> Unit) {
    // Extreme panoramas get a usable tap target; tall images don't create an unbounded layout.
    val ratio = (image.width.toFloat() / image.height).coerceIn(0.05f, 16f)
    Image(image, contentDescription ?: stringResource(R.string.file_preview_zoom), Modifier.fillMaxWidth().aspectRatio(ratio)
        .clickable(role = Role.Button, onClick = onExpand), contentScale = ContentScale.Fit)
}

@Composable
internal fun PreviewBitmapLightbox(image: ImageBitmap, onDismiss: () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xE0000000)).clipToBounds(), contentAlignment = Alignment.Center) {
            Image(image, stringResource(R.string.file_preview_zoom), Modifier.fillMaxSize()
                .imageZoom(image, image.width.toFloat() / image.height, onDismiss), contentScale = ContentScale.Fit)
            IconBtn(R.drawable.dsw_close_outline, onDismiss, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp),
                size = 48.dp, iconSize = 20.dp, tint = Color.White, contentDescription = stringResource(R.string.close))
        }
    }
}
