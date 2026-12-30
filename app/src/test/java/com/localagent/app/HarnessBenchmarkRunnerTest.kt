package com.localagent.app

import com.localagent.app.core.evals.HarnessBenchmarkRunner
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.MockLlmClient
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.model.PermissionPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HarnessBenchmarkRunnerTest {

    @Test
    fun fixedModelHarnessBenchmarkRunsAllIsolatedTasksAndComputesMetrics() = runBlocking {
        val runner = HarnessBenchmarkRunner()
        val policy = PermissionPolicy(
            mode = PermissionMode.UNRESTRICTED,
            criticGateEnabled = false,
            adaptiveEffortRoutingEnabled = true,
            autoCompactEnabled = true,
            progressiveCloudTools = false
        )

        val report = runner.run(
            llmClient = MockLlmClient(),
            config = LlmConfig(ModelProviderType.MOCK),
            basePolicy = policy
        )

        assertEquals(8, report.totalCount)
        assertTrue("Expected high mock pass rate (got ${report.passedCount}/${report.totalCount})", report.passedCount >= 7)
        assertTrue("Expected positive token accounting", report.totalTokens > 0)
        assertEquals(0.0, report.totalCostUsd, 1e-9)
        assertTrue(report.harnessProfileLabel.contains("Cascade"))
        assertTrue(report.toMarkdown().contains("Fixed-Model Harness Benchmark"))
    }
}
