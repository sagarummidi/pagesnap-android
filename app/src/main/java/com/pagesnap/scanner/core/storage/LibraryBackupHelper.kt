package com.pagesnap.scanner.core.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class BackupSummary(
    val filesIncluded: Int,
    val totalBytesWritten: Long
)

/**
 * 100% offline local library backup builder.
 * Packages all immutable originals, processed scans, thumbnails, and Room database files
 * into a single portable .zip archive written to any user-selected location (SAF).
 */
object LibraryBackupHelper {

    suspend fun exportLibraryBackup(
        context: Context,
        outputStream: OutputStream
    ): BackupSummary = withContext(Dispatchers.IO) {
        var count = 0
        var bytes = 0L

        ZipOutputStream(BufferedOutputStream(outputStream, 64 * 1024)).use { zip ->
            fun addDirectory(baseDir: File, prefix: String) {
                if (!baseDir.exists()) return
                baseDir.walkTopDown().forEach { file ->
                    if (file.isFile && !file.path.contains("/temp/") && !file.path.contains("/exports/")) {
                        val rel = file.relativeTo(baseDir).path.replace('\\', '/')
                        zip.putNextEntry(ZipEntry("$prefix/$rel"))
                        FileInputStream(file).use { input ->
                            bytes += input.copyTo(zip)
                        }
                        zip.closeEntry()
                        count++
                    }
                }
            }

            // 1. Scan files (originals, processed, thumbs)
            addDirectory(context.filesDir, "files")

            // 2. Room database files
            val dbDir = context.getDatabasePath("pagesnap.db").parentFile
            if (dbDir != null && dbDir.exists()) {
                dbDir.listFiles()?.filter { it.isFile && it.name.startsWith("pagesnap") }?.forEach { dbFile ->
                    zip.putNextEntry(ZipEntry("databases/${dbFile.name}"))
                    FileInputStream(dbFile).use { input ->
                        bytes += input.copyTo(zip)
                    }
                    zip.closeEntry()
                    count++
                }
            }

            zip.flush()
        }

        BackupSummary(filesIncluded = count, totalBytesWritten = bytes)
    }
}
