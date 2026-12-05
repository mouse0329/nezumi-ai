package com.nezumi_ai.data.inference.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelListFetcherTest {

    @Test
    fun dropsImageAndSpeechModelsButKeepsChatLlms() {
        val openai = CloudApiKeyStore.Provider.OPENAI
        val gemini = CloudApiKeyStore.Provider.GEMINI
        val ollama = CloudApiKeyStore.Provider.OLLAMA_LOCAL

        assertFalse(LocalModelListFetcher.isChatUsable(openai, "gpt-image-1.5"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "gpt-image-2.6-sunburst"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "dall-e-3"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "gpt-4o-mini-tts"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "gpt-4o-audio-preview"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "gpt-audio-mini"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "whisper-1"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "tts-1"))
        assertFalse(LocalModelListFetcher.isChatUsable(openai, "sora-2"))
        assertTrue(LocalModelListFetcher.isChatUsable(openai, "gpt-4o"))
        assertTrue(LocalModelListFetcher.isChatUsable(openai, "gpt-4o-mini"))
        assertTrue(LocalModelListFetcher.isChatUsable(openai, "gpt-5"))
        assertTrue(LocalModelListFetcher.isChatUsable(openai, "gpt-6-luna"))
        assertTrue(LocalModelListFetcher.isChatUsable(openai, "gpt-5-chat-latest"))
        assertTrue(LocalModelListFetcher.isChatUsable(openai, "o3-mini"))

        assertFalse(LocalModelListFetcher.isChatUsable(gemini, "gemini-2.5-flash-image"))
        assertFalse(LocalModelListFetcher.isChatUsable(gemini, "gemini-3-pro-image-preview"))
        assertFalse(LocalModelListFetcher.isChatUsable(gemini, "gemini-2.5-flash-native-audio-preview"))
        assertFalse(LocalModelListFetcher.isChatUsable(gemini, "imagen-3.0-generate-002"))
        assertFalse(LocalModelListFetcher.isChatUsable(gemini, "veo-3.1-generate"))
        assertTrue(LocalModelListFetcher.isChatUsable(gemini, "gemini-2.5-flash"))
        assertTrue(LocalModelListFetcher.isChatUsable(gemini, "gemini-3-pro"))

        assertFalse(LocalModelListFetcher.isChatUsable(ollama, "flux:schnell"))
        assertFalse(LocalModelListFetcher.isChatUsable(ollama, "qwen-image"))
        assertTrue(LocalModelListFetcher.isChatUsable(ollama, "qwen2-audio"))
        assertTrue(LocalModelListFetcher.isChatUsable(ollama, "qwen2.5-vl"))
    }
}
