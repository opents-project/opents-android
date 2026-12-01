package org.opents.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal fun decodeArtwork(open: () -> InputStream?, maximumSide: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth in 1..12_000 && bounds.outHeight in 1..12_000) { "Invalid image." }
    val sample = BitmapFactory.Options().apply {
        while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize.coerceAtLeast(1) > maximumSide) {
            inSampleSize = inSampleSize.coerceAtLeast(1) * 2
        }
    }
    return requireNotNull(open()?.use { BitmapFactory.decodeStream(it, null, sample) }) { "Invalid image." }
}

internal fun fileArtwork(file: File, maximumSide: Int): Bitmap =
    decodeArtwork({ file.inputStream() }, maximumSide)

internal fun artworkRevision(file: File): String =
    MessageDigest.getInstance("MD5").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

@Composable
internal fun ServerArtwork(
    artworkKey: String?,
    size: Dp,
    label: String?,
    load: suspend () -> Bitmap?,
) {
    val bitmap by produceState<Bitmap?>(null, artworkKey) {
        value = null
        if (artworkKey != null) value = load()
    }
    bitmap?.let { Image(it.asImageBitmap(), label, Modifier.size(size)) }
}
