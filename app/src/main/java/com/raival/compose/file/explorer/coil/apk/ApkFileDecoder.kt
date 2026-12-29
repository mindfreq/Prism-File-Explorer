package com.raival.compose.file.explorer.coil.apk

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.raival.compose.file.explorer.App.Companion.globalClass
import android.graphics.Bitmap
import com.raival.compose.file.explorer.coil.requestedPx
import com.raival.compose.file.explorer.common.drawableToBitmap
import com.raival.compose.file.explorer.screen.main.tab.files.misc.FileMimeType.apkFileType
import java.io.File

class ApkFileDecoder(
    private val source: File,
    private val options: Options,
) : Decoder {
    override suspend fun decode(): DecodeResult? {
        val packageManager = globalClass.packageManager
        packageManager.getPackageArchiveInfo(source.absolutePath, 0)?.let { apkInfo ->
            apkInfo.applicationInfo?.apply {
                sourceDir = source.absolutePath
                publicSourceDir = source.absolutePath
                loadIcon(packageManager).drawableToBitmap()?.let { bitmap ->
                    val requested = options.requestedPx(fallback = 192)
                    val largest = maxOf(bitmap.width, bitmap.height)
                    val scaled = if (largest > requested) {
                        val scale = requested.toFloat() / largest
                        Bitmap.createScaledBitmap(
                            bitmap,
                            (bitmap.width * scale).toInt().coerceAtLeast(1),
                            (bitmap.height * scale).toInt().coerceAtLeast(1),
                            true
                        )
                    } else {
                        bitmap
                    }
                    return DecodeResult(scaled.asImage(), scaled !== bitmap)
                }
            }
        }
        return null
    }

    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader
        ): Decoder? {
            val file = result.source.file().toFile()
            if (file.exists() && file.extension.lowercase() == apkFileType) {
                return ApkFileDecoder(file, options)
            }
            return null
        }
    }
}