package com.localagent.app.ui.coordinators

import com.localagent.app.core.llm.GgufRamEstimate
import com.localagent.app.core.llm.LlamaCppBridge
import com.localagent.app.core.model.LocalModelInfo
import com.localagent.app.ui.AppContainer

/**
 * Focused models coordinator extracted from MainViewModel (Wave 2 v1.4.7):
 * Encapsulates local GGUF RAM estimation, active-model micro-benchmarking,
 * and background model deletion / unloading.
 */
class ModelsCoordinator(
    private val container: AppContainer
) {
    fun estimateGgufRam(fileBytes: Long, nCtx: Int): GgufRamEstimate =
        container.modelHub.estimateGgufRam(fileBytes, nCtx)

    suspend fun benchmarkActiveModel(maxGenTokens: Int = 24): LlamaCppBridge.LocalBenchmarkResult =
        container.modelHub.benchmarkActiveModel(maxGenTokens = maxGenTokens)

    fun deleteInstalledModel(model: LocalModelInfo, forceUnload: Boolean = false) {
        if (forceUnload || LlamaCppBridge.loadedPath() == model.filePath) {
            LlamaCppBridge.unloadModel()
        }
        container.modelHub.deleteInstalledModel(model)
    }
}
