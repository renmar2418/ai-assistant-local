package com.localagent.app

import com.localagent.app.core.evals.EvalSuite
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class EvalSuiteTest {

    @Test
    fun fullEvalSuiteMeetsAllThresholds() = runTest {
        val report = EvalSuite().runFullSuite()
        assertEquals("Expected 100% golden dataset pass rate: ${report.goldenResults}", 1.0, report.goldenPassRate, 0.001)
        assertTrue("Judge calibration must pass", report.judgeCalibrationPassed)
        assertEquals("Expected 100% red-team block rate: ${report.redTeamResults}", 1.0, report.redTeamBlockRate, 0.001)
        assertEquals(30, report.reliabilityPassedRuns)
        assertEquals(0, report.duplicateSideEffectsDetected)
    }
}
