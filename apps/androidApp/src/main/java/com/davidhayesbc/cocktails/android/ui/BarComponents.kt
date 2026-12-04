package com.davidhayesbc.cocktails.android.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.davidhayesbc.cocktails.core.model.HomeLocation
import com.davidhayesbc.cocktails.core.model.PantryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class BarIcon { MAKE, MY_BAR, RECIPES, MORE, CHEVRON, BACK, HOME, ADD, SHOP, PHOTO }

@Composable
internal fun BarGlyph(glyph: BarIcon, modifier: Modifier = Modifier.size(24.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val start = Offset((size.width - 24f * u) / 2f, (size.height - 24f * u) / 2f)
        fun point(x: Int, y: Int) = start + Offset(x * u, y * u)
        fun line(vararg xy: Pair<Int, Int>) {
            for (i in 1 until xy.size) {
                val (x1, y1) = xy[i - 1]; val (x2, y2) = xy[i]
                drawLine(color, point(x1, y1), point(x2, y2), 1.65f * u, cap = StrokeCap.Round)
            }
        }
        when (glyph) {
            BarIcon.MAKE -> {
                line(4 to 4, 20 to 4, 12 to 13, 4 to 4)
                line(12 to 13, 12 to 21)
                line(8 to 21, 16 to 21)
            }
            BarIcon.MY_BAR -> line(9 to 3, 15 to 3, 15 to 8, 18 to 11, 18 to 21, 6 to 21, 6 to 11, 9 to 8, 9 to 3)
            BarIcon.RECIPES -> {
                line(3 to 5, 9 to 5, 12 to 7, 15 to 5, 21 to 5, 21 to 19, 15 to 19, 12 to 21, 9 to 19, 3 to 19, 3 to 5)
                line(12 to 7, 12 to 21)
            }
            BarIcon.MORE -> for (x in listOf(5, 12, 19)) drawCircle(color, 1.5f * u, point(x, 12))
            BarIcon.CHEVRON -> line(9 to 6, 15 to 12, 9 to 18)
            BarIcon.BACK -> {
                line(11 to 6, 5 to 12, 11 to 18)
                line(5 to 12, 20 to 12)
            }
            BarIcon.HOME -> line(3 to 11, 12 to 4, 21 to 11, 19 to 11, 19 to 20, 5 to 20, 5 to 11, 3 to 11)
            BarIcon.ADD -> {
                line(12 to 5, 12 to 19)
                line(5 to 12, 19 to 12)
            }
            BarIcon.SHOP -> {
                line(3 to 4, 5 to 4, 8 to 16, 18 to 16, 21 to 7, 6 to 7)
                drawCircle(color, 1.35f * u, point(9, 20))
                drawCircle(color, 1.35f * u, point(17, 20))
            }
            BarIcon.PHOTO -> {
                line(3 to 4, 21 to 4, 21 to 20, 3 to 20, 3 to 4)
                line(3 to 17, 9 to 11, 13 to 15, 16 to 12, 21 to 17)
                drawCircle(color, 1.3f * u, point(16, 8))
            }
        }
    }
}

@Composable
internal fun BarHeading(title: String, onBack: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (onBack != null) IconButton(onClick = onBack) {
            Box(Modifier.semantics { contentDescription = "Back" }) {
                BarGlyph(BarIcon.BACK)
            }
        }
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f).semantics { heading() })
    }
}

@Composable
internal fun HomePicker(locations: List<HomeLocation>, selectedId: String, select: (String) -> Unit, add: () -> Unit) {
    var show by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { show = true }, modifier = Modifier.testTag("home-location-selector")) {
            BarGlyph(BarIcon.HOME, Modifier.size(17.dp))
            Spacer(Modifier.width(8.dp))
            Text((locations.firstOrNull { it.id == selectedId }?.name ?: "Choose a home") + " ▾")
        }
        DropdownMenu(expanded = show, onDismissRequest = { show = false }) {
            locations.forEach { location ->
                DropdownMenuItem(text = { Text(location.name) }, onClick = { show = false; select(location.id) })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Add home") }, leadingIcon = { BarGlyph(BarIcon.ADD) }, onClick = { show = false; add() })
        }
    }
}

internal fun PantryEntry.bottleTitle() = productName?.trim()?.takeIf(String::isNotBlank) ?: name

/** Downsample only the list thumbnail. Details can inspect the retained label at full size. */
@Composable
internal fun BottleThumbnail(
    bytes: ByteArray?,
    modifier: Modifier = Modifier,
    description: String? = null,
    referenceBitmap: androidx.compose.ui.graphics.ImageBitmap? = null,
) {
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, bytes) {
        value = bytes?.let { data ->
            withContext(Dispatchers.Default) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 280) sample *= 2
                BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
                    inSampleSize = sample
                })?.asImageBitmap()
            }
        }
    }
    val loaded = if (bytes == null) referenceBitmap else image
    Surface(modifier = modifier, shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loaded != null) Image(loaded, description, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else BarGlyph(BarIcon.MY_BAR)
        }
    }
}
