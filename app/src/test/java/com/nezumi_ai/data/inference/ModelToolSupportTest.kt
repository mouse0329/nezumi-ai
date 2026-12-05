package com.nezumi_ai.data.inference

import com.nezumi_ai.utils.ImportedModelCapabilities
import com.nezumi_ai.utils.ImportedModelCapabilityStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ModelToolSupportTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun selectedGgufTemplateDeterminesSupportEvenWithOldSavedSetting() = runBlocking {
        val file = File(context.cacheDir, "tool-support.gguf").apply { writeText("test") }
        val path = file.absolutePath
        ImportedModelCapabilityStore.set(context, path, ImportedModelCapabilities(toolCallingEnabled = false))
        val seen = mutableListOf<String?>()
        val probe: suspend (Boolean, String, String?) -> Boolean = { isGguf, _, template ->
            assertTrue(isGguf)
            seen.add(template)
            template == "tool template"
        }
        PromptTemplateStore.setSelection(context, path, PromptTemplateStore.TemplateSelection("custom", "tool template"))
        assertTrue(ModelToolSupport.resolve(context, path, probe))
        PromptTemplateStore.setSelection(context, path, PromptTemplateStore.TemplateSelection("custom", "no tools"))
        assertFalse(ModelToolSupport.resolve(context, path, probe))
        PromptTemplateStore.setSelection(context, path, PromptTemplateStore.TemplateSelection("custom", ""))
        assertFalse(ModelToolSupport.resolve(context, path, probe))
        assertEquals(listOf("tool template", "no tools"), seen)
        PromptTemplateStore.clear(context, path)
        ImportedModelCapabilityStore.clear(context, path)
        file.delete()
        Unit
    }

    @Test
    fun liteRtLmUsesApiAndLegacyTaskRetainsManualSetting() = runBlocking {
        val file = File(context.cacheDir, "tool-support.litertlm").apply { writeText("test") }
        val task = File(context.cacheDir, "tool-support.task").absolutePath
        val probe: suspend (Boolean, String, String?) -> Boolean = { isGguf, path, template ->
            assertFalse(isGguf)
            assertEquals(file.absolutePath, path)
            assertEquals(null, template)
            true
        }
        ImportedModelCapabilityStore.set(context, file.absolutePath, ImportedModelCapabilities(toolCallingEnabled = false))
        assertTrue(ModelToolSupport.resolve(context, file.absolutePath, probe))
        ImportedModelCapabilityStore.set(context, task, ImportedModelCapabilities(toolCallingEnabled = true))
        assertTrue(ModelToolSupport.resolve(context, task, probe))
        ImportedModelCapabilityStore.set(context, task, ImportedModelCapabilities(toolCallingEnabled = false))
        assertFalse(ModelToolSupport.resolve(context, task, probe))
        ImportedModelCapabilityStore.clear(context, file.absolutePath)
        ImportedModelCapabilityStore.clear(context, task)
        file.delete()
        Unit
    }

    @Test
    fun embeddedToolUseTemplateTakesPriorityOnlyInAutoMode() = runBlocking {
        val file = File(context.cacheDir, "tool-use-template.gguf")
        val bytes = ByteArrayOutputStream()
        fun uint32(value: Int) = bytes.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
        fun uint64(value: Long) = bytes.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())
        fun string(value: String) {
            val encoded = value.toByteArray(Charsets.UTF_8)
            uint64(encoded.size.toLong())
            bytes.write(encoded)
        }
        uint32(0x46554747)
        uint32(3)
        uint64(0)
        uint64(2)
        string("tokenizer.chat_template")
        uint32(8)
        string("default template")
        string("tokenizer.chat_template.tool_use")
        uint32(8)
        string("tool-use template")
        file.writeBytes(bytes.toByteArray())
        val probe: suspend (Boolean, String, String?) -> Boolean = { _, _, template ->
            template == "tool-use template"
        }
        val path = file.absolutePath
        PromptTemplateStore.clear(context, path)
        assertTrue(ModelToolSupport.resolve(context, path, probe))
        PromptTemplateStore.setSelection(context, path, PromptTemplateStore.TemplateSelection("custom", "default template"))
        assertFalse(ModelToolSupport.resolve(context, path, probe))
        PromptTemplateStore.clear(context, path)
        file.delete()
        Unit
    }

    @Test
    fun probeFailureIsNotTreatedAsUnsupported() = runBlocking {
        val file = File(context.cacheDir, "probe-failure.litertlm").apply { writeText("test") }
        try {
            ModelToolSupport.resolve(context, file.absolutePath) { _, _, _ ->
                throw IllegalStateException("probe failed")
            }
            fail("Expected probe failure")
        } catch (e: IllegalStateException) {
            assertEquals("probe failed", e.message)
        } finally {
            file.delete()
        }
    }

    @Test
    fun cloudModelIdsAreNotTreatedAsLocalPaths() = runBlocking {
        assertTrue(ModelToolSupport.resolve(context, "cloud:openai/gpt-4o") { _, _, _ ->
            fail("Cloud model should not be probed")
            false
        })
    }

    @Test
    fun persistentCacheTracksModelAndTemplateChanges() = runBlocking {
        val file = File(context.cacheDir, "persistent-support.gguf").apply { writeText("test") }
        val path = file.absolutePath
        val first = PromptTemplateStore.TemplateSelection("custom", "first")
        val second = PromptTemplateStore.TemplateSelection("custom", "second")
        var probes = 0
        val probe: suspend (android.content.Context, Boolean, String, String?) -> Boolean = { _, _, _, template ->
            probes++
            template == "first"
        }
        PromptTemplateStore.setSelection(context, path, first)
        assertTrue(ModelToolSupport.isSupportedWithProbe(context, path, probe))
        assertEquals(true, ModelToolSupport.cached(context, path))
        assertTrue(ModelToolSupport.isSupportedWithProbe(context, path, probe))
        assertEquals(1, probes)
        PromptTemplateStore.setSelection(context, path, second)
        assertEquals(null, ModelToolSupport.cached(context, path))
        assertFalse(ModelToolSupport.isSupportedWithProbe(context, path, probe))
        assertEquals(false, ModelToolSupport.cached(context, path))
        assertEquals(2, probes)
        file.appendText("changed")
        assertEquals(null, ModelToolSupport.cached(context, path))
        assertFalse(ModelToolSupport.isSupportedWithProbe(context, path, probe))
        assertEquals(3, probes)
        PromptTemplateStore.clear(context, path)
        file.delete()
        Unit
    }

    @Test
    fun failedProbeDoesNotPersistAResult() = runBlocking {
        val file = File(context.cacheDir, "uncached-failure.litertlm").apply { writeText("test") }
        try {
            ModelToolSupport.isSupportedWithProbe(context, file.absolutePath) { _, _, _, _ ->
                throw IllegalStateException("probe failed")
            }
            fail("Expected probe failure")
        } catch (e: IllegalStateException) {
            assertEquals("probe failed", e.message)
            assertEquals(null, ModelToolSupport.cached(context, file.absolutePath))
        } finally {
            file.delete()
        }
    }
}
