package com.nullsora.latticeui.client

import net.neoforged.neoforge.common.ModConfigSpec
import net.neoforged.fml.event.config.ModConfigEvent

/** Common-safe declaration: dedicated servers register no client-only classes. */
object LatticeUIClientConfig {
    private val builder = ModConfigSpec.Builder()
        .translation("latticeui.configuration.development")
        .push("development")
    @JvmField val DEVELOPMENT_ENABLED: ModConfigSpec.BooleanValue = builder
        .comment("Allow explicit F8 diagnostics. Restart the client after changing this option; never enabled automatically by a development environment.")
        .translation("latticeui.configuration.development.enabled")
        .gameRestart()
        .define("enabled", false)
    private val development = ClientDevelopmentSnapshot()
    val developmentEnabled: Boolean get() = development.enabled

    private val containerTabs = builder.pop()
        .translation("latticeui.configuration.containerTabs")
        .push("containerTabs")
    private val collectBackground = containerTabs
        .comment("Include background carried container pages in double-click collection.")
        .translation("latticeui.configuration.containerTabs.collectBackgroundPages")
        .define("collectBackgroundPages", false)
    private val supplyBackground = containerTabs
        .comment("Include background carried container pages as ingredient sources once recipe filling is available.")
        .translation("latticeui.configuration.containerTabs.supplyBackgroundPages")
        .define("supplyBackgroundPages", false)
    private val taskbar = containerTabs.pop()
        .comment("Auto-hide the taskbar in both the inventory and shared overlay instead of reserving the bottom 18 GUI pixels.")
        .translation("latticeui.configuration.autoHideTaskbar")
        .define("autoHideTaskbar", false)
    @JvmField val SPEC: ModConfigSpec = builder.build()

    val autoHideTaskbar: Boolean get() = SPEC.isLoaded && taskbar.get()
    val collectBackgroundPages: Boolean get() = SPEC.isLoaded && collectBackground.get()
    val supplyBackgroundPages: Boolean get() = SPEC.isLoaded && supplyBackground.get()

    /** Loading, not Reloading: the first loaded value is the startup capability snapshot. */
    @JvmStatic fun loaded(event: ModConfigEvent.Loading) {
        if (event.config.spec !== SPEC) return
        val raw = try { event.config.loadedConfig?.config()?.get<Any?>("development.enabled") } catch (_: Exception) { null }
        development.capture(raw)
    }
}

/** Missing/unloaded/malformed values are false. No runtime toggle or second-loading upgrade. */
internal class ClientDevelopmentSnapshot {
    private var startup: Boolean? = null
    val enabled get() = startup == true
    fun capture(raw: Any?) { if (startup == null) startup = raw is Boolean && raw }
}
