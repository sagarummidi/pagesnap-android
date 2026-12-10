package com.pagesnap.scanner

import com.pagesnap.scanner.core.common.AppError
import com.pagesnap.scanner.core.common.ProcessingStage
import com.pagesnap.scanner.core.common.ProcessingStageMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanSessionStateTest {

    @Test
    fun happyPathTransitionsSucceed() {
        var stage = ProcessingStage.NEW
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.CAPTURING)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.CAPTURED)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.PROCESSING)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.PROCESSED)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.OCR_PENDING)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.OCR_COMPLETE)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.READY_FOR_REVIEW)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.EXPORTING)
        stage = ProcessingStageMachine.transition(stage, ProcessingStage.EXPORTED)
        assertEquals(ProcessingStage.EXPORTED, stage)
    }

    @Test
    fun retryFromFailedRetryableSucceeds() {
        val failed = ProcessingStageMachine.transition(ProcessingStage.PROCESSING, ProcessingStage.FAILED_RETRYABLE)
        val retried = ProcessingStageMachine.transition(failed, ProcessingStage.PROCESSING)
        assertEquals(ProcessingStage.PROCESSING, retried)
        assertTrue(ProcessingStageMachine.canTransition(ProcessingStage.FAILED_RETRYABLE, ProcessingStage.OCR_PENDING))
    }

    @Test(expected = AppError.InvalidStateTransition::class)
    fun jumpingDirectlyFromNewToExportedThrows() {
        assertFalse(ProcessingStageMachine.canTransition(ProcessingStage.NEW, ProcessingStage.EXPORTED))
        ProcessingStageMachine.transition(ProcessingStage.NEW, ProcessingStage.EXPORTED)
    }
}
