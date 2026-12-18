package dev.myvault.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter

object VaultThumbnailTags {
    /** On the image while loading or after a failure. */
    const val PENDING = "thumbnail_pending"

    /** On the image once it is shown. */
    const val LOADED = "thumbnail_loaded"

    /** The failure icon. */
    const val ERROR = "thumbnail_error"
}

/**
 * One thumbnail through the app's [imageLoader] (ADR 0013): a neutral
 * placeholder while loading, an icon when it cannot be shown. A failure only
 * affects this slot. When the slot leaves the composition (scrolled away or
 * the vault locked), the request is cancelled; the decoded image stays only
 * in the bounded memory cache.
 *
 * @param model what the loader understands (a `ThumbnailRef` in the app).
 */
@Composable
fun VaultThumbnail(
    model: Any?,
    imageLoader: ImageLoader,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var state by remember(model) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
    val loaded = state is AsyncImagePainter.State.Success
    val background = if (loaded) Modifier else Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
    Box(modifier = modifier.then(background), contentAlignment = Alignment.Center) {
        AsyncImage(
            model = model,
            contentDescription = contentDescription,
            imageLoader = imageLoader,
            contentScale = contentScale,
            onState = { state = it },
            modifier =
                Modifier.matchParentSize().testTag(
                    if (loaded) VaultThumbnailTags.LOADED else VaultThumbnailTags.PENDING,
                ),
        )
        if (state is AsyncImagePainter.State.Error) {
            Icon(
                painter = painterResource(VaultIcons.Error),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp).testTag(VaultThumbnailTags.ERROR),
            )
        }
    }
}
