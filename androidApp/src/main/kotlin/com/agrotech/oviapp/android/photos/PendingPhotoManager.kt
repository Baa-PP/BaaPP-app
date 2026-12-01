package com.agrotech.oviapp.android.photos

import android.content.Context
import android.net.Uri
import com.agrotech.oviapp.photos.LocalPhotoCompressor
import com.agrotech.oviapp.photos.LocalPhotoFileOps
import com.agrotech.oviapp.photos.PhotoCompressionConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

object PendingPhotoManager {
    fun readBoundedBytes(
        inputStream: InputStream,
        maxBytes: Int = PhotoCompressionConfig.MAX_SOURCE_BYTES,
    ): ByteArray {
        val buffer = ByteArray(8 * 1024)
        val output = ByteArrayOutputStream()
        var totalRead = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read == -1) break
            totalRead += read
            if (totalRead > maxBytes) {
                throw IllegalStateException("La fotografía supera el tamaño máximo permitido (15 MB).")
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    fun compressAndSaveFromUri(
        context: Context,
        uri: Uri,
        dirName: String,
        filePrefix: String,
    ): Pair<String, Int> {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("No se pudo abrir la fotografía seleccionada.")
        val inputBytes = stream.use { readBoundedBytes(it) }
        val compressed = LocalPhotoCompressor.compressToTarget(
            inputBytes = inputBytes,
            maxBytes = PhotoCompressionConfig.MAX_TARGET_BYTES,
        )
        val photosDir = File(context.filesDir, dirName)
        val fileName = "${filePrefix}_${System.currentTimeMillis()}.${compressed.format.extension}"
        val savedPath = LocalPhotoFileOps.writeAtomically(
            directoryPath = photosDir.absolutePath,
            fileName = fileName,
            bytes = compressed.bytes,
        )
        return savedPath to compressed.sizeBytes
    }

    fun deleteIfOwned(filesDir: File, dirName: String, path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val ownedDir = File(filesDir, dirName).canonicalPath
            LocalPhotoFileOps.deleteIfExists(path, allowedDirectoryPath = ownedDir)
        }
    }

    fun readOwnedLocalPhotoBytes(filesDir: File, path: String, maxBytes: Int): ByteArray? {
        val target = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val allowed = PhotoCompressionConfig.OWNED_PENDING_PHOTO_DIRS.any { dirName ->
            val ownedDir = runCatching { File(filesDir, dirName).canonicalFile }.getOrNull()
            ownedDir != null && target.parentFile == ownedDir
        }
        if (!allowed || !target.isFile) return null
        val size = target.length()
        if (size <= 0L || size > maxBytes.toLong()) return null
        return target.readBytes()
    }
}
