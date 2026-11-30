package com.agrotech.oviapp.android.photos

import com.agrotech.oviapp.photos.PhotoCompressionConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PendingPhotoManagerTest {

    @Test
    fun readOwnedLocalPhotoBytesAllowsAllOwnedPendingPhotoDirsIncludingBirthPhotos() {
        val filesDir = Files.createTempDirectory("oviapp_files_dir").toFile()
        val foreignDir = Files.createTempDirectory("oviapp_foreign_dir").toFile()
        try {
            val expectedBytes = byteArrayOf(1, 2, 3, 4, 5)
            for (dirName in PhotoCompressionConfig.OWNED_PENDING_PHOTO_DIRS) {
                val ownedDir = File(filesDir, dirName).apply { mkdirs() }
                val file = File(ownedDir, "photo.jpg").apply { writeBytes(expectedBytes) }
                val loaded = PendingPhotoManager.readOwnedLocalPhotoBytes(filesDir, file.absolutePath, 1024)
                assertNotNull(loaded, "Expected $dirName to be recognized as an owned photo dir")
                assertContentEquals(expectedBytes, loaded)
            }
            assertTrue(
                PhotoCompressionConfig.PENDING_BIRTH_PHOTOS_DIR_NAME in PhotoCompressionConfig.OWNED_PENDING_PHOTO_DIRS
            )

            // Reject foreign directory and size overflow
            val foreignFile = File(foreignDir, "evil.jpg").apply { writeBytes(expectedBytes) }
            assertNull(PendingPhotoManager.readOwnedLocalPhotoBytes(filesDir, foreignFile.absolutePath, 1024))

            val birthFile = File(File(filesDir, PhotoCompressionConfig.PENDING_BIRTH_PHOTOS_DIR_NAME), "birth.jpg")
            birthFile.writeBytes(ByteArray(2048))
            assertNull(PendingPhotoManager.readOwnedLocalPhotoBytes(filesDir, birthFile.absolutePath, 1024))
        } finally {
            filesDir.deleteRecursively()
            foreignDir.deleteRecursively()
        }
    }

    @Test
    fun deleteIfOwnedOnlyDeletesFilesInsideSpecifiedOwnedDirectory() {
        val filesDir = Files.createTempDirectory("oviapp_del_dir").toFile()
        val outsideDir = Files.createTempDirectory("oviapp_out_dir").toFile()
        try {
            val birthDir = File(filesDir, PhotoCompressionConfig.PENDING_BIRTH_PHOTOS_DIR_NAME).apply { mkdirs() }
            val ownedFile = File(birthDir, "birth_1.jpg").apply { writeBytes(byteArrayOf(7, 8)) }
            val outsideFile = File(outsideDir, "keep.jpg").apply { writeBytes(byteArrayOf(7, 8)) }

            PendingPhotoManager.deleteIfOwned(
                filesDir,
                PhotoCompressionConfig.PENDING_BIRTH_PHOTOS_DIR_NAME,
                outsideFile.absolutePath,
            )
            assertTrue(outsideFile.exists(), "Must never delete file outside owned directory")

            PendingPhotoManager.deleteIfOwned(
                filesDir,
                PhotoCompressionConfig.PENDING_BIRTH_PHOTOS_DIR_NAME,
                ownedFile.absolutePath,
            )
            assertFalse(ownedFile.exists())
        } finally {
            filesDir.deleteRecursively()
            outsideDir.deleteRecursively()
        }
    }

    @Test
    fun readBoundedBytesRejectsOversizedInput() {
        val ok = PendingPhotoManager.readBoundedBytes(ByteArrayInputStream(ByteArray(16)), maxBytes = 16)
        assertEquals(16, ok.size)

        assertFailsWith<IllegalStateException> {
            PendingPhotoManager.readBoundedBytes(ByteArrayInputStream(ByteArray(17)), maxBytes = 16)
        }
    }
}
