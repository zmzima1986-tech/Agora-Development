package com.newoether.agora.developer

import com.newoether.agora.model.ToolExecutionStates
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.viewmodel.finalToolState
import org.junit.Assert.assertEquals
import org.junit.Test

class DeveloperToolStatusTest {
    @Test fun terminalJobStateIsNotMistakenForCommandSuccess() {
        for (state in listOf("queued", "running", "stopping", "settling")) {
            assertEquals(ToolExecutionStates.BACKGROUND_RUNNING,
                finalToolState(ToolExecutionResult(text = """{"job_id":"fixture","state":"$state"}"""), "project_terminal"))
        }
        assertEquals(ToolExecutionStates.FAILED,
            finalToolState(ToolExecutionResult(text = """{"job_id":"fixture","state":"failed"}"""), "project_terminal"))
        assertEquals(ToolExecutionStates.STOPPED,
            finalToolState(ToolExecutionResult(text = """{"job_id":"fixture","state":"cancelled"}"""), "project_terminal"))
    }

    @Test fun acceptedWorkflowIsNotCompletedBuild() {
        assertEquals(ToolExecutionStates.BACKGROUND_RUNNING,
            finalToolState(ToolExecutionResult(text = """{"accepted":true,"status":"requested"}"""), "project_github"))
        assertEquals(ToolExecutionStates.FAILED,
            finalToolState(ToolExecutionResult(text = """{"status":"completed","conclusion":"failure"}"""), "project_github"))
        assertEquals(ToolExecutionStates.SUCCEEDED,
            finalToolState(ToolExecutionResult(text = """{"status":"completed","conclusion":"success"}"""), "project_github"))
    }
}
