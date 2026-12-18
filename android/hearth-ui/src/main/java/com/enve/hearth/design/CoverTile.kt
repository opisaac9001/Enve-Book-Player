package com.enve.hearth.design

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.enve.core.data.model.AppMediaType

val LocalHearthImageLoader = staticCompositionLocalOf<ImageLoader?> { null }

internal fun coverAspectRatio(mediaType: AppMediaType?): Float = when (mediaType) {
    AppMediaType.AUDIOBOOK, AppMediaType.PODCAST -> 1f
    else -> 2f / 3f
}

@Composable
fun CoverTile(
    model: Any?,
    modifier: Modifier = Modifier,
    ambient: Color = Hearth.palette.ember,
    contentDescription: String? = null,
    mediaType: AppMediaType? = null,
    progress: Float = 0f,
    isFinished: Boolean = false,
    title: String? = null,
    author: String? = null,
    binding: CoverBinding = CoverBinding.Standard,
    pressInteraction: InteractionSource? = null,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Cover)
    val aspectRatio = coverAspectRatio(mediaType)
    val bound = aspectRatio < 1f
    val lift = rememberCoverPressLift(pressInteraction)
    val imageModel = model?.takeUnless { it is String && it.isBlank() }
    var imageFailed by remember(imageModel) { mutableStateOf(false) }
    val designed = !title.isNullOrBlank() && (imageModel == null || imageFailed)
    val shadowElevation = when (binding) {
        CoverBinding.Flat -> 3.dp
        CoverBinding.Standard -> 10.dp
        CoverBinding.Featured -> 14.dp
    }
    val statusDescription = when {
        isFinished -> "Finished"
        progress > 0f -> "${(progress.coerceIn(0f, 1f) * 100).toInt()} percent complete"
        else -> null
    }
    val coverDescription = listOfNotNull(contentDescription, statusDescription)
        .joinToString(", ")
        .takeIf(String::isNotEmpty)

    val shaped = Modifier
        .coverFlight(model, title)
        .then(modifier)
        .aspectRatio(aspectRatio)
        .coverPressLift(lift)
        .coverBindingBehind(binding, bound, palette, eink)
        .then(if (eink.suppressShadows) Modifier else Modifier.shadow(shadowElevation, shape, clip = false))
        .drawBehind {
            if (palette.decorated && !eink.active) {
                val edge = (size.width * 0.03f).coerceIn(1.5.dp.toPx(), 4.dp.toPx())
                val corner = CornerRadius(Hearth.Radius.Cover.toPx())
                drawRoundRect(palette.wood, topLeft = Offset(edge * 2, edge * 1.5f), size = size, cornerRadius = corner)
                drawRoundRect(palette.outline, topLeft = Offset(edge * 2, edge * 1.5f), size = size, cornerRadius = corner, style = Stroke(1.dp.toPx()))
                drawRoundRect(palette.pageEdge, topLeft = Offset(edge, edge * 0.75f), size = size, cornerRadius = corner)
                drawRoundRect(palette.outline.copy(alpha = 0.45f), topLeft = Offset(edge, edge * 0.75f), size = size, cornerRadius = corner, style = Stroke(0.75.dp.toPx()))
            }
        }
        .clip(shape)
        .background(if (eink.active) palette.bgElevated else ambient.copy(alpha = 0.18f))
        .then(
            when {
                eink.active -> Modifier.border(1.5.dp, palette.text, shape)
                palette.decorated -> Modifier.border(1.5.dp, palette.outline, shape)
                else -> Modifier.border(1.dp, palette.hairline, shape)
            },
        )
        .coverSpine(binding, bound, eink)
        .then(
            if (coverDescription != null) {
                Modifier.semantics(mergeDescendants = true) {
                    this.contentDescription = coverDescription
                }
            } else {
                Modifier
            },
        )

    Box(shaped, contentAlignment = Alignment.Center) {
        if (designed) {
            DesignedCover(title.orEmpty(), author)
        } else {
            Icon(
                Icons.AutoMirrored.Outlined.MenuBook,
                contentDescription = null,
                tint = palette.textTertiary,
            )
        }
        if (imageModel != null) {
            val loader = LocalHearthImageLoader.current
            val request = rememberCoverImageModel(imageModel)
            if (loader != null) {
                AsyncImage(
                    request, null, loader,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    onSuccess = { imageFailed = false },
                    onError = { imageFailed = true },
                )
            } else {
                AsyncImage(
                    request, null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    onSuccess = { imageFailed = false },
                    onError = { imageFailed = true },
                )
            }
        }
        if (isFinished) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(palette.bg.copy(alpha = if (eink.active) 0.22f else 0.42f)),
            )
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(palette.bgElevated.copy(alpha = 0.92f))
                    .padding(4.dp),
            ) {
                Icon(
                    Icons.Outlined.Check,
                    contentDescription = null,
                    tint = if (eink.active) palette.text else palette.textSecondary,
                    modifier = Modifier.size(14.dp),
                )
            }
        } else if (progress > 0f) {
            Ribbon(
                progress = progress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
fun rememberCoverImageModel(model: Any?): Any? {
    val context = LocalContext.current
    return remember(model, context) {
        val url = (model as? String)?.takeIf { it.isNotBlank() } ?: return@remember model
        val cacheKey = stableCoverCacheKey(url)
        ImageRequest.Builder(context)
            .data(url)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .memoryCacheKey(cacheKey)
            .diskCacheKey(cacheKey)
            .build()
    }
}

internal fun stableCoverCacheKey(url: String): String {
    val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return "cover:$url"
    val scheme = parsed.scheme
    val host = parsed.host
    if (scheme.isNullOrBlank() || host.isNullOrBlank()) return "cover:$url"

    val port = parsed.port.takeIf { it != -1 }?.let { ":$it" }.orEmpty()
    val path = parsed.encodedPath.orEmpty()
    val query = parsed.queryParameterNames
        .filterNot { it.lowercase() in COVER_CACHE_KEY_IGNORED_QUERY_PARAMS }
        .sorted()
        .flatMap { name ->
            parsed.getQueryParameters(name).map { value -> "${Uri.encode(name)}=${Uri.encode(value)}" }
        }
        .joinToString("&")
        .takeIf { it.isNotBlank() }
        ?.let { "?$it" }
        .orEmpty()

    return "cover:${scheme.lowercase()}://${host.lowercase()}$port$path$query"
}

private val COVER_CACHE_KEY_IGNORED_QUERY_PARAMS = setOf(
    "token",
    "access_token",
    "auth",
    "authorization",
    "api_key",
    "apikey",
    "key",
    "signature",
    "sig",
    "expires",
    "expiry",
    "x-plex-token",
)
