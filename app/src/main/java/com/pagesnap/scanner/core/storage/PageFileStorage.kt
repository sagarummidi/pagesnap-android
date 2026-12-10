package com.pagesnap.scanner.core.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.DispatcherProvider
import com.pagesnap.scanner.core.common.ErrorCode
import com.pagesnap.scanner.core.common.SafeLogger
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class StoredImageResult(
    val filePath: String,
    val byteSize: Long,
    val width: Int,
    val height: Int
)

data class StorageStats(
    val totalAppBytes: Long,
    val availableFreeBytes: Long
)

interface PageFileStorage {
    suspend fun saveOriginal(
        documentId: String,
        pageId: String,
        inputStream: InputStream,
        extension: String = "jpg"
    ): StoredImageResult

    suspend fun saveProcessed(
        documentId: String,
        pageId: String,
        bytes: ByteArray,
        extension: String = "jpg"
    ): StoredImageResult

    suspend fun generateThumbnail(
        documentId: String,
        pageId: String,
        sourcePath: String,
        maxDimensionPx: Int = 320
    ): String?

    suspend fun deleteDocumentFiles(documentId: String)
    suspend fun cleanUnusedTempFiles(activeTempFileNames: Set<String> = emptySet()): Int
    suspend fun getStorageStats(): StorageStats
    fun ensureFreeSpace(requiredBytes: Long)
}

class FileSystemPageStorage(
    private val rootDir: File,
    private val dispatchers: DispatcherProvider,
    private val freeSpaceProvider: (File) -> Long = { it.usableSpace },
    private val minFreeBufferBytes: Long = 20L * 1024L * 1024L // 20 MB safety floor
) : PageFileStorage {

    private val docsDir: File get() = File(rootDir, "documents").apply { mkdirs() }
    private val tempDir: File get() = File(rootDir, "temp").apply { mkdirs() }
    private val exportsDir: File get() = File(rootDir, "exports").apply { mkdirs() }

    override fun ensureFreeSpace(requiredBytes: Long) {
        rootDir.mkdirs()
        val available = freeSpaceProvider(rootDir)
        val needed = requiredBytes + minFreeBufferBytes
        if (available < needed) {
            SafeLogger.warn("PageFileStorage", "insufficient_storage", ErrorCode.INSUFFICIENT_STORAGE)
            throw AppError.InsufficientStorage(available, needed)
        }
    }

    override suspend fun saveOriginal(
        documentId: String,
        pageId: String,
        inputStream: InputStream,
        extension: String
    ): StoredImageResult = withContext(dispatchers.io) {
        ensureFreeSpace(2L * 1024L * 1024L)
        val originalsDir = File(File(docsDir, documentId), "originals").apply { mkdirs() }
        val finalFile = File(originalsDir, "$pageId.$extension")
        if (finalFile.exists()) {
            throw AppError.OriginalImmutableConflict(finalFile.absolutePath)
        }

        val tmpFile = File(tempDir, "orig_${pageId}_${System.nanoTime()}.tmp")
        try {
            var written = 0L
            FileOutputStream(tmpFile).use { out ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = inputStream.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    written += read
                }
                out.flush()
                runCatching { out.fd.sync() }
            }

            if (written <= 0L || !tmpFile.exists() || tmpFile.length() <= 0L) {
                tmpFile.delete()
                throw AppError.EmptyOrCorruptImage("Imported image stream was empty.")
            }

            val bounds = decodeBounds(tmpFile)
            if (bounds.first <= 0 || bounds.second <= 0) {
                tmpFile.delete()
                throw AppError.EmptyOrCorruptImage("Image could not be decoded as a valid bitmap.")
            }

            atomicMove(tmpFile, finalFile)
            verifyNonZero(finalFile)

            SafeLogger.info("PageFileStorage", "original_saved", mapOf("bytes" to finalFile.length()))
            StoredImageResult(
                filePath = finalFile.absolutePath,
                byteSize = finalFile.length(),
                width = bounds.first,
                height = bounds.second
            )
        } catch (e: AppError) {
            tmpFile.delete()
            throw e
        } catch (e: Exception) {
            tmpFile.delete()
            SafeLogger.error("PageFileStorage", "original_write_failed", ErrorCode.FILE_WRITE_FAILED, e)
            throw AppError.FileWriteFailed("Failed to save original page image.", e)
        }
    }

    override suspend fun saveProcessed(
        documentId: String,
        pageId: String,
        bytes: ByteArray,
        extension: String
    ): StoredImageResult = withContext(dispatchers.io) {
        if (bytes.isEmpty()) {
            throw AppError.EmptyOrCorruptImage("Processed image payload was empty.")
        }
        ensureFreeSpace(bytes.size.toLong())
        val processedDir = File(File(docsDir, documentId), "processed").apply { mkdirs() }
        val finalFile = File(processedDir, "$pageId.$extension")
        val tmpFile = File(tempDir, "proc_${pageId}_${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmpFile).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            val bounds = decodeBounds(tmpFile)
            atomicMove(tmpFile, finalFile)
            verifyNonZero(finalFile)
            StoredImageResult(
                filePath = finalFile.absolutePath,
                byteSize = finalFile.length(),
                width = bounds.first,
                height = bounds.second
            )
        } catch (e: AppError) {
            tmpFile.delete()
            throw e
        } catch (e: Exception) {
            tmpFile.delete()
            throw AppError.FileWriteFailed("Failed to write processed image.", e)
        }
    }

    override suspend fun generateThumbnail(
        documentId: String,
        pageId: String,
        sourcePath: String,
        maxDimensionPx: Int
    ): String? = withContext(dispatchers.io) {
        val srcFile = File(sourcePath)
        if (!srcFile.exists() || srcFile.length() == 0L) return@withContext null

        val thumbsDir = File(File(docsDir, documentId), "thumbnails").apply { mkdirs() }
        val finalFile = File(thumbsDir, "${pageId}_thumb.jpg")
        val tmpFile = File(tempDir, "thumb_${pageId}_${System.nanoTime()}.tmp")

        try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(srcFile.absolutePath, opts)
            val maxSrc = maxOf(opts.outWidth, opts.outHeight)
            if (maxSrc <= 0) return@withContext null

            var sampleSize = 1
            while (maxSrc / (sampleSize * 2) >= maxDimensionPx) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bitmap = BitmapFactory.decodeFile(srcFile.absolutePath, decodeOpts) ?: return@withContext null
            try {
                FileOutputStream(tmpFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    out.flush()
                    runCatching { out.fd.sync() }
                }
            } finally {
                bitmap.recycle()
            }

            if (tmpFile.length() <= 0L) {
                tmpFile.delete()
                return@withContext null
            }
            atomicMove(tmpFile, finalFile)
            finalFile.absolutePath
        } catch (e: Exception) {
            tmpFile.delete()
            SafeLogger.warn("PageFileStorage", "thumbnail_failed", ErrorCode.FILE_WRITE_FAILED)
            null
        }
    }

    override suspend fun deleteDocumentFiles(documentId: String) = withContext(dispatchers.io) {
        val docFolder = File(docsDir, documentId)
        if (docFolder.exists()) {
            docFolder.deleteRecursively()
        }
    }

    override suspend fun cleanUnusedTempFiles(activeTempFileNames: Set<String>): Int = withContext(dispatchers.io) {
        val files = tempDir.listFiles() ?: return@withContext 0
        var removed = 0
        for (file in files) {
            if (file.name !in activeTempFileNames && file.delete()) {
                removed++
            }
        }
        removed
    }

    override suspend fun getStorageStats(): StorageStats = withContext(dispatchers.io) {
        docsDir.mkdirs()
        exportsDir.mkdirs()
        val used = folderSize(docsDir) + folderSize(exportsDir) + folderSize(tempDir)
        StorageStats(
            totalAppBytes = used,
            availableFreeBytes = freeSpaceProvider(rootDir)
        )
    }

    private fun decodeBounds(file: File): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth to opts.outHeight
    }

    private fun atomicMove(src: File, dst: File) {
        try {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            if (dst.exists()) dst.delete()
            if (!src.renameTo(dst)) {
                throw AppError.FileWriteFailed("Atomic rename failed.")
            }
        }
    }

    private fun verifyNonZero(file: File) {
        if (!file.exists() || file.length() <= 0L) {
            throw AppError.FileWriteFailed("Output file missing or empty after write.")
        }
    }

    private fun folderSize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total
    }
}
