package com.nullsora.latticeui.client.config

import com.google.gson.JsonParser
import com.nullsora.latticeui.client.LatticeUIClientConfig
import net.neoforged.neoforge.common.ModConfigSpec
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ConfigLocalizationTest {
    @Test fun `real DevMode config declares translated section option and restart requirement in both languages`() {
        val spec = LatticeUIClientConfig.SPEC
        val option = spec.spec.get<ModConfigSpec.ValueSpec>("development.enabled")
        assertAll(
            { assertEquals("latticeui.configuration.development", spec.getLevelTranslationKey(listOf("development"))) },
            { assertEquals("latticeui.configuration.development.enabled", option.translationKey) },
            { assertEquals(ModConfigSpec.RestartType.GAME, option.restartType()) },
            { assertEquals(false, LatticeUIClientConfig.DEVELOPMENT_ENABLED.default) },
        )
        for (language in listOf("zh_cn", "en_us")) {
            val json = javaClass.getResourceAsStream("/assets/latticeui/lang/$language.json")!!.reader().use { JsonParser.parseReader(it).asJsonObject }
            for (key in listOf("development", "development.button", "development.tooltip", "development.enabled", "development.enabled.tooltip")) {
                assertTrue(json["latticeui.configuration.$key"]?.asString?.isNotBlank() == true, "$language missing $key")
            }
            assertTrue(json.keySet().none { it.startsWith("latticeui.configuration.shulker") || it.startsWith("latticeui.configuration.ender") },
                "retired title defaults must not leave obsolete config translations in $language")
            assertTrue(json.has("screen.latticeui.carried_container.titled"), "live title-variant labels are not obsolete")
            assertTrue(json.has("latticeui.configuration.carriedShulkerAccess"), "live server permissions are not obsolete")
        }
    }
}
