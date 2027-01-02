package io.github.jackwener.dsh.core.designsystem

import android.view.WindowManager
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import io.github.jackwener.dsh.R

/** The chat title and its previews share one origin, including when the window is resized. */
@Stable
internal class PreviewCapsuleAnchor {
    var bounds by mutableStateOf<Rect?>(null)
    var title by mutableStateOf("")
    var titleVisibility by mutableFloatStateOf(1f)
}

internal val LocalPreviewCapsuleAnchor = staticCompositionLocalOf<PreviewCapsuleAnchor?> { null }

@Composable
internal fun CapsulePreviewHost(content: @Composable () -> Unit) {
    val anchor = remember { PreviewCapsuleAnchor() }
    CompositionLocalProvider(LocalPreviewCapsuleAnchor provides anchor, content = content)
}

/** Also used by the resting chat title; the expanded toolbar keeps its shape and typography. */
@Composable
internal fun TitleCapsule(
    title: String,
    modifier: Modifier = Modifier,
    onTitle: (() -> Unit)? = null,
    plain: Boolean = false,
    titleOverflow: TextOverflow = TextOverflow.Ellipsis,
    @DrawableRes icon: Int? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    titleMenu: @Composable () -> Unit = {},
) {
    val skin = LocalSkin.current
    val fill = skin.titleColor(Dsh.colors, plain)
    val topInk = LocalWallInk.current.top
    val colors = when {
        plain && topInk != Color.Unspecified -> Dsh.colors.copy(labelPrimary = topInk, labelSecondary = topInk)
        !plain && skin.headerFill.isEmpty() -> Dsh.colors
        else -> skin.barPalette(Dsh.colors, fill)
    }
    Surface(modifier, shape = skin.controlShape(Radius.lg), color = fill, contentColor = colors.labelPrimary,
        shadowElevation = if (plain) 0.dp else 1.dp,
        border = if (plain) null else androidx.compose.foundation.BorderStroke(Hairline, Dsh.colors.borderL1)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CompositionLocalProvider(LocalDshColors provides colors) { leading?.invoke() }
            Box(Modifier.weight(1f).fillMaxHeight()
                .then(if (onTitle != null) Modifier.clickable(role = Role.Button, onClick = onTitle) else Modifier),
                contentAlignment = Alignment.Center) {
                Row(Modifier.padding(horizontal = if (leading == null) 12.dp else 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) DIcon(icon, size = 16.dp, tint = colors.labelSecondary)
                    key(title) {
                        Text(title, Modifier.weight(1f, fill = false),
                            style = DshType.s14m, color = colors.labelPrimary, maxLines = 1, softWrap = false,
                            overflow = titleOverflow)
                    }
                    if (onTitle != null && leading != null) DIcon(R.drawable.dsw_chevron_down_outline, size = 10.dp, tint = colors.labelPrimary)
                }
                titleMenu()
            }
            CompositionLocalProvider(LocalDshColors provides colors) { trailing() }
        }
    }
}

@Composable
internal fun CapsuleMenuItem(
    text: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    description: String? = null,
    selected: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = Dsh.colors
    val ink = if (danger) colors.error else colors.labelPrimary
    DropdownMenuItem(
        text = {
            Column {
                Text(text, style = DshType.s14, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (description != null) Text(description, style = DshType.xxs12, color = colors.labelSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }, onClick = onClick, enabled = enabled,
        leadingIcon = icon?.let { { DIcon(it, size = 19.dp, tint = ink) } },
        trailingIcon = if (selected) ({ DIcon(R.drawable.dsw_check_outline, size = 18.dp) }) else null,
        colors = MenuDefaults.itemColors(textColor = ink, leadingIconColor = ink),
    )
}

/** A modal preview grows out of the actual chat capsule; its content has no second toolbar. */
@Composable
internal fun CapsulePreview(
    title: String,
    onClose: () -> Unit,
    titleOverflow: TextOverflow = TextOverflow.Ellipsis,
    @DrawableRes icon: Int? = null,
    onTitle: (() -> Unit)? = null,
    dismissEnabled: Boolean = true,
    expandedReading: Boolean = false,
    progress: Float? = null,
    titleMenu: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val anchor = LocalPreviewCapsuleAnchor.current
    val origin = remember(anchor) { anchor?.bounds }
    val visibility = remember { MutableTransitionState(false).apply { targetState = true } }
    val transition = updateTransition(visibility, label = "preview capsule")
    val spatial = spring<Float>(dampingRatio = .9f, stiffness = 400f)
    val effects = tween<Float>(durationMillis = 160)
    val rawExpansion by transition.animateFloat(
        transitionSpec = { spatial },
        label = "expansion",
    ) { if (it) 1f else 0f }
    val expansion = rawExpansion.coerceIn(0f, 1f)
    val opacity by transition.animateFloat(
        transitionSpec = { effects }, label = "opacity",
    ) { if (it) 1f else 0f }
    // Reveal the actual chat capsule continuously; no copy-to-host handoff on dialog disposal.
    SideEffect { anchor?.titleVisibility = 1f - expansion }
    val latestClose by rememberUpdatedState(onClose)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val close = {
        if (dismissEnabled) {
            focus.clearFocus()
            keyboard?.hide()
            visibility.targetState = false
        }
    }
    DisposableEffect(anchor) {
        focus.clearFocus()
        keyboard?.hide()
        onDispose { anchor?.titleVisibility = 1f }
    }
    LaunchedEffect(visibility.isIdle, visibility.currentState, visibility.targetState) {
        if (visibility.isIdle && !visibility.currentState && !visibility.targetState) latestClose()
    }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        dismissOnBackPress = true, dismissOnClickOutside = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            // Compose owns the whole transition, including restoring the host title.
            window?.setWindowAnimations(0)
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val safeTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val safeBottom = maxOf(WindowInsets.navigationBars.getBottom(density), WindowInsets.ime.getBottom(density))
                .let { with(density) { it.toDp() } }
            val originTop = origin?.let { with(density) { it.top.toDp() } } ?: (safeTop + 8.dp)
            val top = originTop.coerceIn(safeTop, maxOf(safeTop, maxHeight - safeBottom - 112.dp))
            val targetWidth = (maxWidth - 16.dp).coerceIn(1.dp, 760.dp)
            val capsuleTargetWidth = (targetWidth - 48.dp).coerceAtLeast(152.dp)
            val fromWidth = origin?.let { with(density) { it.width.toDp() } } ?: 152.dp
            val width = lerp(fromWidth.coerceAtMost(capsuleTargetWidth), capsuleTargetWidth, expansion)
            val height = 44.dp
            val panelTop = top + 44.dp + 14.dp
            val bottomGap = 24.dp
            val panelHeight = (maxHeight - safeBottom - panelTop - bottomGap).coerceAtLeast(1.dp)
            Box(Modifier.fillMaxSize().background(Color(0xFF39465E).copy(alpha = .34f * opacity))
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null, onClick = close))
            Surface(Modifier.align(Alignment.TopCenter).offset(y = panelTop).width(targetWidth).height(panelHeight)
                .graphicsLayer {
                    alpha = opacity
                    scaleY = expansion.coerceAtLeast(.001f)
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 0f)
                }, shape = Radius.xl, color = if (Dsh.colors.isDark) Dsh.colors.floating else SugarChatSurface.composer, shadowElevation = 0.dp) {
                Column(content = content)
            }
            Box(Modifier.align(Alignment.TopCenter).offset(y = top).width(width).height(height)) {
                TitleCapsule(title, Modifier.fillMaxSize().graphicsLayer { alpha = expansion }, onTitle,
                    titleOverflow = titleOverflow, trailing = actions, titleMenu = titleMenu)
                if (progress != null && expansion > 0f) Box(Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth(.8f).height(2.dp).clip(CircleShape)) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(.03f, 1f)).fillMaxHeight().background(Dsh.colors.brandPrimary))
                }
            }
        }
    }
}
