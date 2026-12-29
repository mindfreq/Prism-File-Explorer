package com.raival.compose.file.explorer.coil.audio

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.raival.compose.file.explorer.coil.requestedPx
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.audioFileType
import java.io.File

class AudioFileDecoder(
    private val source: File,
    private val options: Options,
) : Decoder {
    override suspend fun decode(): DecodeResult? {
        return try {
            val metadata = MediaMetadataRetriever()
            metadata.setDataSource(source.absolutePath)

            val albumArt = metadata.embeddedPicture
            metadata.release()

            if (albumArt != null) {
                // Sample down to the requested thumbnail size instead of
                // decoding full-size embedded art for a list icon.
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(albumArt, 0, albumArt.size, bounds)
                val requested = options.requestedPx(fallback = 256)
                var sampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= requested) {
                    sampleSize *= 2
                }
                val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val bitmap = BitmapFactory.decodeByteArray(albumArt, 0, albumArt.size, decodeOptions)
                if (bitmap != null) {
                    DecodeResult(
                        image = bitmap.asImage(),
                        isSampled = sampleSize > 1
                    )
                } else null
            } else null
        } catch (_: Exception) {
            null
        }
    }

    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader
        ): Decoder? {
            val file = result.source.file().toFile()
            if (file.exists() && audioFileType.contains(file.extension)) {
                return AudioFileDecoder(file, options)
            }
            return null
        }
    }
}