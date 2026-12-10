package com.pagesnap.scanner.core.common

import android.util.Log

enum class ErrorCode {
    INSUFFICIENT_STORAGE,
    EMPTY_OR_CORRUPT_IMAGE,
    ORIGINAL_IMMUTABLE_CONFLICT,
    FILE_WRITE_FAILED,
    FILE_NOT_FOUND,
    DATABASE_ERROR,
    INVALID_STATE_TRANSITION,
    PERMISSION_DENIED,
    UNKNOWN
}

sealed class AppError(
    val code: ErrorCode,
    override val message: String,
    override val cause: Throwable? = null
) : Exception(message, cause) {
    class InsufficientStorage(availableBytes: Long, requiredBytes: Long) : AppError(
        ErrorCode.INSUFFICIENT_STORAGE,
        "Not enough free storage (available=$availableBytes, required=$requiredBytes)"
    )

    class EmptyOrCorruptImage(detail: String) : AppError(
        ErrorCode.EMPTY_OR_CORRUPT_IMAGE,
        detail
    )

    class OriginalImmutableConflict(path: String) : AppError(
        ErrorCode.ORIGINAL_IMMUTABLE_CONFLICT,
        "Refused to overwrite immutable original file: $path"
    )

    class FileWriteFailed(detail: String, cause: Throwable? = null) : AppError(
        ErrorCode.FILE_WRITE_FAILED,
        detail,
        cause
    )

    class InvalidStateTransition(from: String, to: String) : AppError(
        ErrorCode.INVALID_STATE_TRANSITION,
        "Invalid state transition from $from to $to"
    )
}

/**
 * Privacy-preserving structured logger.
 * Never logs document titles, page contents, filenames, or OCR text.
 */
object SafeLogger {
    private const val TAG = "PageSnap"

    fun info(component: String, event: String, metadata: Map<String, Any?> = emptyMap()) {
        val safeMeta = metadata.entries.joinToString(", ") { (k, v) -> "$k=$v" }
        val line = if (safeMeta.isEmpty()) "[$component] $event" else "[$component] $event {$safeMeta}"
        runCatching { Log.i(TAG, line) }
    }

    fun warn(component: String, event: String, errorCode: ErrorCode? = null) {
        val line = "[$component] $event" + (errorCode?.let { " code=$it" } ?: "")
        runCatching { Log.w(TAG, line) }
    }

    fun error(component: String, event: String, errorCode: ErrorCode, throwable: Throwable? = null) {
        val line = "[$component] $event code=$errorCode"
        runCatching { Log.e(TAG, line, throwable) }
    }
}
