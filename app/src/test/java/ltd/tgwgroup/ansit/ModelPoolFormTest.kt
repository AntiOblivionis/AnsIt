package ltd.tgwgroup.ansit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPoolFormTest {
    private fun provider() = ProviderForm(id = "p1", preset = "custom", name = "P1",
        address = "https://example.com/v1", key = "sk-1")

    @Test fun manualTypeToggleFlipsMultimodalFlag() {
        val pool = ModelPoolForm(listOf(provider().addModel("glm-4.5", knownMultimodal = true)))
        assertTrue(pool.providers[0].models[0].multimodal)
        val flipped = pool.toggleMultimodal("p1", "glm-4.5")
        assertFalse(flipped.providers[0].models[0].multimodal)
        assertTrue(flipped.toggleMultimodal("p1", "glm-4.5").providers[0].models[0].multimodal)
    }

    @Test fun addModelUsesCloudTypeThenNameGuess() {
        val cloud = listOf(ModelCatalog.CloudModel("qwen-plus", true))
        val provider = provider().copy(catalog = cloud)
        // 云端明确给出类型时以云端为准（即使名称不含视觉关键词）。
        assertEquals(true, provider.addModel("qwen-plus").models[0].multimodal)
        // 云端未给出类型时按名称推断。
        assertEquals(true, provider.addModel("qwen-vl-max").models[0].multimodal)
        assertEquals(false, provider.addModel("deepseek-chat").models[0].multimodal)
    }

    @Test fun recognitionSelectionFallsBackToFirstMultimodalAndClearsOnRemove() {
        val withModels = ModelPoolForm(listOf(
            provider().addModel("deepseek-chat", knownMultimodal = false)
                .addModel("qwen-vl-max", knownMultimodal = true)))
        assertEquals("p1" to "qwen-vl-max", withModels.effectiveRecognition())
        val selected = withModels.copy(recognitionProviderId = "p1", recognitionModel = "qwen-vl-max")
        assertEquals("p1" to "qwen-vl-max", selected.effectiveRecognition())
        val removed = selected.removeProvider("p1")
        assertTrue(removed.providers.isEmpty())
        assertEquals("", removed.recognitionProviderId)
        assertEquals(null, removed.effectiveRecognition())
    }

    @Test fun countsReflectRolesAndTypes() {
        val pool = ModelPoolForm(listOf(
            provider().addModel("vision-a", knownMultimodal = true).addModel("text-a", knownMultimodal = false)))
            .toggleEnabled("p1", "vision-a").toggleEnabled("p1", "text-a")
            .toggleJudge("p1", "text-a")
        assertEquals(1, pool.enabledMultimodalCount())
        assertEquals(1, pool.enabledTextCount())
        assertEquals(1, pool.judgeCount())
        assertTrue(pool.hasMultimodalModel())
    }

    @Test fun semanticIgnoresTransientCatalogState() {
        val base = ModelPoolForm(listOf(provider().addModel("vision-a", knownMultimodal = true)))
        val withCatalog = base.copy(providers = listOf(base.providers[0].copy(
            catalog = listOf(ModelCatalog.CloudModel("vision-a", true)), catalogLoading = true)))
        assertEquals(base.semantic(), withCatalog.semantic())
        val changed = base.toggleEnabled("p1", "vision-a")
        assertTrue(base.semantic() != changed.semantic())
    }
}
