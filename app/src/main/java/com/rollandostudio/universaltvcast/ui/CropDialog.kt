package com.rollandostudio.universaltvcast.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rollandostudio.universaltvcast.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Recadrer la photo de l'écran d'attente : la photo dans un cadre au format de la télé (16:9), qu'on fait glisser et
 * qu'on pince pour zoomer. La photo couvre toujours tout le cadre (pas de bande noire). [onDone] reçoit le rectangle
 * gardé, en fraction de l'image (gauche, haut, droite, bas).
 */
@Composable
fun CropDialog(original: File, onDismiss: () -> Unit, onDone: (Float, Float, Float, Float) -> Unit) {
    // Image d'aperçu réduite (1600 px) : légère en mémoire, même sur un petit téléphone.
    val img by produceState<ImageBitmap?>(null, original) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(original.path, o)
                var k = 1
                while (max(o.outWidth, o.outHeight) / (k * 2) >= 1600) k *= 2
                BitmapFactory.decodeFile(original.path, BitmapFactory.Options().apply { inSampleSize = k })?.asImageBitmap()
            }.getOrNull()
        }
    }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var frame by remember { mutableStateOf(IntSize.Zero) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(24.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.crop_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.crop_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clipToBounds().background(Color.Black).onSizeChanged { frame = it }
                    .border(2.dp, MaterialTheme.colorScheme.primary)
                    .pointerInput(img, frame) {
                        val b = img ?: return@pointerInput
                        detectTransformGestures { _, pan, gestureZoom, _ ->
                            zoom = (zoom * gestureZoom).coerceIn(1f, 5f)
                            offset = clamp(offset + pan, b, frame, zoom)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val b = img
                if (b == null) CircularProgressIndicator()
                else Canvas(Modifier.fillMaxSize()) {
                    val s = scaleFor(b, frame, zoom)
                    val w = b.width * s; val h = b.height * s
                    val o = clamp(offset, b, frame, zoom)
                    drawImage(b, dstOffset = IntOffset(((size.width - w) / 2 + o.x).toInt(), ((size.height - h) / 2 + o.y).toInt()),
                        dstSize = IntSize(w.toInt(), h.toInt()))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                Button(enabled = img != null && frame.width > 0, onClick = {
                    val b = img ?: return@Button
                    val s = scaleFor(b, frame, zoom)
                    val o = clamp(offset, b, frame, zoom)
                    // Ce que le cadre montre, en pixels de l'image d'aperçu, puis en fraction de l'image.
                    val left = b.width / 2f + (-frame.width / 2f - o.x) / s
                    val top = b.height / 2f + (-frame.height / 2f - o.y) / s
                    val right = b.width / 2f + (frame.width / 2f - o.x) / s
                    val bottom = b.height / 2f + (frame.height / 2f - o.y) / s
                    onDone((left / b.width).coerceIn(0f, 1f), (top / b.height).coerceIn(0f, 1f),
                        (right / b.width).coerceIn(0f, 1f), (bottom / b.height).coerceIn(0f, 1f))
                }) { Text(stringResource(R.string.action_ok)) }
            }
        }
    }
}

/** Échelle de l'image : elle couvre tout le cadre (la plus petite qui le remplit), multipliée par le zoom. */
private fun scaleFor(b: ImageBitmap, frame: IntSize, zoom: Float): Float {
    if (frame.width == 0) return 1f
    return max(frame.width.toFloat() / b.width, frame.height.toFloat() / b.height) * zoom
}

/** Décalage gardé dans les limites : l'image ne laisse jamais voir le fond. */
private fun clamp(o: Offset, b: ImageBitmap, frame: IntSize, zoom: Float): Offset {
    val s = scaleFor(b, frame, zoom)
    val mx = max(0f, (b.width * s - frame.width) / 2f)
    val my = max(0f, (b.height * s - frame.height) / 2f)
    return Offset(min(mx, max(-mx, o.x)), min(my, max(-my, o.y)))
}
