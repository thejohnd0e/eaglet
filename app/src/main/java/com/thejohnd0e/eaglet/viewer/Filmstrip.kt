package com.thejohnd0e.eaglet.viewer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.gallery.fileName
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.media.MediaLoader
import com.thejohnd0e.eaglet.media.MediaResult

/** Large enough to see the pictures, but on a low screen the file itself needs the room more. */
@Composable
private fun thumbnailSize(): Dp {
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    return (height * 0.13f).coerceIn(56.dp, 144.dp)
}

/** The neighbouring files. The chosen one stays in the middle. */
@Composable
internal fun Filmstrip(media: MediaLoader, ref: SessionRef, items: List<Item>, index: Int, onSelect: (String) -> Unit) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = index)
    val size = thumbnailSize()
    val edge = with(LocalDensity.current) { size.roundToPx() }
    LaunchedEffect(index, items, edge) {
        val width = list.layoutInfo.viewportSize.width
        val aside = ((width - edge) / 2).coerceAtLeast(0)
        val isNear = kotlin.math.abs(index - list.firstVisibleItemIndex) < 30
        if (isNear && width > 0) list.animateScrollToItem(index, -aside) else list.scrollToItem(index, -aside)
    }
    LazyRow(
        state = list,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(items, key = { it.id }) { item ->
            Thumbnail(media, ref, item, size, item.id == items.getOrNull(index)?.id) { onSelect(item.id) }
        }
    }
}

@Composable
private fun Thumbnail(media: MediaLoader, ref: SessionRef, item: Item, size: Dp, isSelected: Boolean, onClick: () -> Unit) {
    // With a margin: the tile is square, and the picture's short side has to fill it.
    val edge = with(LocalDensity.current) { size.roundToPx() } * 3 / 2
    // The grid already has some picture in memory: show it at once and replace a small one with a sharp one later.
    val result by produceState(peekAny(media, ref, item), ref, item, edge) {
        if (peekAny(media, ref, item, edge) == null) {
            val sharp = media.preview(ref, item, edge)
            if (sharp.bitmap != null || value?.bitmap == null) value = sharp
        }
    }
    val bitmap = result?.bitmap
    val shape = RoundedCornerShape(8.dp)
    val name = stringResource(R.string.viewer_thumbnail, fileName(item))
    Box(
        Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (isSelected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .selectable(isSelected, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(remember(bitmap) { bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (result != null) {
            Text(item.ext.uppercase(), Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}

internal val MediaResult.bitmap
    get() = when (this) {
        is MediaResult.Image -> bitmap
        is MediaResult.Cover -> bitmap
        else -> null
    }

/** The largest of the thumbnails already loaded. [atLeast] leaves out those smaller than needed. */
internal fun peekAny(media: MediaLoader, ref: SessionRef, item: Item, atLeast: Int = 0): MediaResult? =
    listOf(1024, 512, 256).filter { it >= atLeast }.firstNotNullOfOrNull { media.peek(ref, item, it) }
