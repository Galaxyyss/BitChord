package com.music.bitchord.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Scale
import com.music.bitchord.data.TitleLogo
import com.music.bitchord.data.TitleLogoStore

@Composable
internal fun rememberTitleLogo(logoKey: String?): TitleLogo? {
    if (logoKey == null) return null
    val context = LocalContext.current
    val store = remember(context) { TitleLogoStore.get(context) }
    return key(logoKey) {
        val flow = remember(store) { store.observe(logoKey) }
        flow.collectAsStateWithLifecycle(initialValue = null).value
    }
}

@Composable
internal fun ReleaseTitleLogo(
    logoKey: String?,
    title: String,
    fullBleed: Boolean,
    gutter: Dp,
    fallback: @Composable () -> Unit,
) {
    val logo = rememberTitleLogo(logoKey)
    if (logo == null) {
        fallback()
        return
    }

    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val width = ((maxWidth - gutter * 2).coerceAtLeast(0.dp)) * if (fullBleed) 0.72f else 0.82f
        val height = if (fullBleed) 104.dp else 80.dp
        val density = LocalDensity.current
        val widthPx = with(density) { width.roundToPx().coerceAtLeast(1) }
        val heightPx = with(density) { height.roundToPx().coerceAtLeast(1) }
        val context = LocalContext.current
        val request = remember(context, logo, widthPx, heightPx) {
            ImageRequest.Builder(context)
                .data(logo.file)
                .size(widthPx, heightPx)
                .scale(Scale.FIT)
                // The stable file path is replaced atomically. Always decode the current bytes.
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .crossfade(false)
                .build()
        }
        var previousPainter by remember(logo.file) { mutableStateOf<Painter?>(null) }
        val state by key(logo) {
            rememberAsyncImagePainter(request, contentScale = ContentScale.Fit).state.collectAsState()
        }
        val painter = when (val current = state) {
            is AsyncImagePainter.State.Success -> current.painter
            is AsyncImagePainter.State.Error -> null
            else -> previousPainter // Keep the old logo on screen while its replacement decodes.
        }
        SideEffect { previousPainter = painter }
        val aspect = painter?.intrinsicSize?.let { it.width / it.height }
        if (painter == null || aspect == null || !aspect.isFinite() || aspect <= 0f) {
            fallback()
        } else {
            val fittedWidth = width.coerceAtMost(height * aspect)
            Image(
                painter = painter,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(fittedWidth, fittedWidth / aspect),
            )
        }
    }
}
