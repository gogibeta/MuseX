package io.github.nanomuse

import io.github.nanomuse.cloud.ClientEvents
import io.github.nanomuse.cloud.Region
import io.github.nanomuse.decisions.DecisionEngine
import io.github.nanomuse.models.ApiKeyPool
import io.github.nanomuse.web.ApifyClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class ByokRedesignTest {
    @Test
    fun bulkKeyParserSplitsAndDeduplicates() {
        val raw = """
            sk-alpha-111111, sk-beta-222222;
            "sk-gamma-333333"
            sk-alpha-111111
            bad
        """.trimIndent()
        val parsed = ApiKeyPool.parseBulkKeys(raw)
        assertEquals(listOf("sk-alpha-111111", "sk-beta-222222", "sk-gamma-333333"), parsed)
    }

    @Test
    fun decisionEngineNormalizesCustomAndDefaultUrls() {
        assertEquals(DecisionEngine.DEFAULT_JEV_BASE_URL, DecisionEngine.normalizeBaseUrl(DecisionEngine.Provider.JEV, ""))
        assertEquals(DecisionEngine.DEFAULT_DREX_BASE_URL, DecisionEngine.normalizeBaseUrl(DecisionEngine.Provider.DREX, null))
        assertEquals("https://100milionseek.top", DecisionEngine.normalizeBaseUrl(DecisionEngine.Provider.JEV, "https://100milionseek.top/v1/systemone/"))
        assertEquals("https://custom.nace.local", DecisionEngine.normalizeBaseUrl(DecisionEngine.Provider.DREX, "https://custom.nace.local/v1"))
    }

    @Test
    fun apifyNormalizesAndSanitizesActorIds() {
        assertEquals("apify~rag-web-browser", ApifyClient.normalizeActorId("apify/rag-web-browser"))
        assertEquals("apify~rag-web-browser", ApifyClient.normalizeActorId("@apify/rag-web-browser"))
        assertEquals("", ApifyClient.normalizeActorId("../../users/me"))
        assertEquals("", ApifyClient.normalizeActorId("owner/actor?token=abc"))
    }

    @Test
    fun telemetryAndChinaRegionAreDisabled() {
        assertFalse(Region.simplifiedChinese(Locale.SIMPLIFIED_CHINESE))
        assertNull(ClientEvents.event("turn.ended", mapOf("ok" to true)))
        assertEquals(0, ClientEvents.pending)
    }
}
