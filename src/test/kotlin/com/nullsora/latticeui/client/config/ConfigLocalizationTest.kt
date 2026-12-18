package com.nullsora.latticeui.client.config

import com.google.gson.JsonParser
import com.nullsora.latticeui.client.LatticeUIClientConfig
import net.neoforged.neoforge.common.ModConfigSpec
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ConfigLocalizationTest {
    @Test fun `one client taskbar setting defaults to fixed for both layouts`() {
        val option = LatticeUIClientConfig.SPEC.spec.get<ModConfigSpec.ValueSpec>("autoHideTaskbar")
        assertEquals(false, option.getDefault())
        assertEquals(ModConfigSpec.RestartType.NONE, option.restartType())
        assertEquals("latticeui.configuration.autoHideTaskbar", option.translationKey)
        assertFalse(LatticeUIClientConfig.autoHideTaskbar)
        for (language in listOf("zh_cn", "en_us")) {
            val json = javaClass.getResourceAsStream("/assets/latticeui/lang/$language.json")!!.reader().use { JsonParser.parseReader(it).asJsonObject }
            for (suffix in listOf("", ".tooltip")) {
                assertTrue(json["latticeui.configuration.autoHideTaskbar$suffix"]?.asString?.isNotBlank() == true, language)
            }
        }
    }

    @Test fun `collection and future ingredient supply are independent opt-in client settings`() {
        val spec = LatticeUIClientConfig.SPEC
        for (setting in listOf("collectBackgroundPages", "supplyBackgroundPages")) {
            val option = spec.spec.get<ModConfigSpec.ValueSpec?>("containerTabs.$setting")
            assertNotNull(option, "Missing client setting $setting")
            assertEquals(false, option!!.getDefault())
            assertEquals(ModConfigSpec.RestartType.NONE, option.restartType())
            assertEquals("latticeui.configuration.containerTabs.$setting", option.translationKey)
        }
        for (language in listOf("zh_cn", "en_us")) {
            val json = javaClass.getResourceAsStream("/assets/latticeui/lang/$language.json")!!.reader().use { JsonParser.parseReader(it).asJsonObject }
            for (key in listOf("containerTabs", "containerTabs.button", "containerTabs.tooltip",
                "containerTabs.collectBackgroundPages", "containerTabs.collectBackgroundPages.tooltip",
                "containerTabs.supplyBackgroundPages", "containerTabs.supplyBackgroundPages.tooltip")) {
                assertTrue(json["latticeui.configuration.$key"]?.asString?.isNotBlank() == true, "$language missing $key")
            }
        }
    }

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
            assertTrue(json.has("screen.latticeui.title_display.always"))
            assertTrue(json.has("screen.latticeui.title_display.on_hover"))
            assertTrue(json.has("latticeui.configuration.carriedShulkerAccess"), "live server permissions are not obsolete")
        }
    }
}
