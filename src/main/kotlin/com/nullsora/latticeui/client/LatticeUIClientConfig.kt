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
    @JvmField val SPEC: ModConfigSpec = builder.pop().build()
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
