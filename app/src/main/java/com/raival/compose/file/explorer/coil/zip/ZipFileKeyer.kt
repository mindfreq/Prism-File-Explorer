package com.raival.compose.file.explorer.coil.zip

import coil3.key.Keyer
import coil3.request.Options
import com.raival.compose.file.explorer.screen.main.tab.files.holder.ZipFileHolder

class ZipFileKeyer : Keyer<ZipFileHolder> {
    override fun key(data: ZipFileHolder, options: Options): String {
        // Include the archive's size and modification time so a cached image
        // is never served after the archive entry was replaced.
        val archive = data.zipTree.source.file
        return "zip_file:${archive.absolutePath}:${archive.length()}:" +
            "${archive.lastModified()}:${data.uniquePath}"
    }
}
