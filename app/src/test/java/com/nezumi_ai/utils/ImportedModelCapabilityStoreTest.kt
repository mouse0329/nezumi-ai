package com.nezumi_ai.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ImportedModelCapabilityStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val path = "/models/test.gguf"

    @Test
    fun autoDetectionDistinguishesUnsetFromExplicitOff() {
        ImportedModelCapabilityStore.clear(context, path)
        ImportedModelCapabilityStore.autoEnableDetectedThinking(context, path, supportsThinking = true)
        assertFalse(ImportedModelCapabilityStore.hasToolCallingSetting(context, path))
        ImportedModelCapabilityStore.set(context, path, ImportedModelCapabilityStore.get(context, path).copy(toolCallingEnabled = false))
        ImportedModelCapabilityStore.autoEnableDetectedThinking(context, path, supportsThinking = true)
        assertTrue(ImportedModelCapabilityStore.hasToolCallingSetting(context, path))
        assertFalse(ImportedModelCapabilityStore.get(context, path).toolCallingEnabled)
    }

    @Test
    fun migrationPreservesUnsetToolSetting() {
        val destination = "/models/renamed.gguf"
        ImportedModelCapabilityStore.clear(context, path)
        ImportedModelCapabilityStore.clear(context, destination)
        ImportedModelCapabilityStore.autoEnableDetectedThinking(context, path, supportsThinking = true)
        ImportedModelCapabilityStore.migrateModelPath(context, path, destination)
        assertFalse(ImportedModelCapabilityStore.hasToolCallingSetting(context, destination))
        ImportedModelCapabilityStore.autoEnableDetectedThinking(context, destination, supportsThinking = true)
        assertFalse(ImportedModelCapabilityStore.hasToolCallingSetting(context, destination))
    }
}
