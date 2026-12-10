package com.pagesnap.scanner.core.common

/**
 * Explicit recoverable lifecycle states for scan sessions and page/document pipelines.
 */
enum class ProcessingStage {
    NEW,
    CAPTURING,
    CAPTURED,
    PROCESSING,
    PROCESSED,
    OCR_PENDING,
    OCR_COMPLETE,
    READY_FOR_REVIEW,
    EXPORTING,
    EXPORTED,
    FAILED_RETRYABLE
}

object ProcessingStageMachine {
    private val allowedTransitions: Map<ProcessingStage, Set<ProcessingStage>> = mapOf(
        ProcessingStage.NEW to setOf(
            ProcessingStage.CAPTURING,
            ProcessingStage.CAPTURED,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.CAPTURING to setOf(
            ProcessingStage.CAPTURED,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.CAPTURED to setOf(
            ProcessingStage.PROCESSING,
            ProcessingStage.READY_FOR_REVIEW,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.PROCESSING to setOf(
            ProcessingStage.PROCESSED,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.PROCESSED to setOf(
            ProcessingStage.OCR_PENDING,
            ProcessingStage.READY_FOR_REVIEW,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.OCR_PENDING to setOf(
            ProcessingStage.OCR_COMPLETE,
            ProcessingStage.READY_FOR_REVIEW,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.OCR_COMPLETE to setOf(
            ProcessingStage.READY_FOR_REVIEW,
            ProcessingStage.EXPORTING,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.READY_FOR_REVIEW to setOf(
            ProcessingStage.PROCESSING,
            ProcessingStage.OCR_PENDING,
            ProcessingStage.EXPORTING,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.EXPORTING to setOf(
            ProcessingStage.EXPORTED,
            ProcessingStage.READY_FOR_REVIEW,
            ProcessingStage.FAILED_RETRYABLE
        ),
        ProcessingStage.EXPORTED to setOf(
            ProcessingStage.READY_FOR_REVIEW,
            ProcessingStage.EXPORTING
        ),
        ProcessingStage.FAILED_RETRYABLE to setOf(
            ProcessingStage.CAPTURING,
            ProcessingStage.CAPTURED,
            ProcessingStage.PROCESSING,
            ProcessingStage.OCR_PENDING,
            ProcessingStage.READY_FOR_REVIEW,
            ProcessingStage.EXPORTING
        )
    )

    fun canTransition(from: ProcessingStage, to: ProcessingStage): Boolean {
        if (from == to) return true
        return allowedTransitions[from]?.contains(to) == true
    }

    fun transition(from: ProcessingStage, to: ProcessingStage): ProcessingStage {
        if (!canTransition(from, to)) {
            throw AppError.InvalidStateTransition(from.name, to.name)
        }
        return to
    }
}
