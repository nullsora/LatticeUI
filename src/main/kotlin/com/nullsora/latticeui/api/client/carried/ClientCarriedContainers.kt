package com.nullsora.latticeui.api.client.carried

import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.mojang.logging.LogUtils
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemStack

/** A client projection of a qualified page. The port still requires an authorized server command. */
class ClientCarriedAccess(val token: Long, val generation: Long, val metadata: ByteArray)

/** A region in a 256×256 GUI sheet. The host owns placement, hit testing and layering. */
data class ClientCarriedSprite(val texture: ResourceLocation, val u: Int, val v: Int, val width: Int, val height: Int) {
    init {
        require(width in 1..256 && height in 1..256 && u in 0..256 - width && v in 0..256 - height)
    }
}

data class ClientCarriedSkin(
    val panel: ClientCarriedSprite,
    val slot: ClientCarriedSprite,
    val button: ClientCarriedSprite,
    val hoveredButton: ClientCarriedSprite,
    val switch: ClientCarriedSprite,
    val hoveredSwitch: ClientCarriedSprite,
)

data class ClientCarriedAction(
    val label: Component,
    val icon: ClientCarriedSprite,
    val upgradeSlot: String? = null,
    val submit: (HostCommandPort) -> Unit,
)

data class ClientCarriedView(val skin: ClientCarriedSkin, val actions: List<ClientCarriedAction> = emptyList())

class ClientCarriedPresentation(
    variants: Set<String>,
    val describe: (ClientCarriedAccess) -> ClientCarriedView?,
) {
    val variants: Set<String> = java.util.Collections.unmodifiableSet(LinkedHashSet(variants))
}

/** Client-only registrations for source-driven modules; nothing here grants inventory access. */
object ClientCarriedContainers {
    internal data class Binding(
        val family: ResourceLocation,
        val moduleType: String,
        private val accepts: (SourceAddress, ItemStack) -> Boolean,
        val presentations: Map<ResourceLocation, ClientCarriedPresentation>,
    ) {
        private var failed = false
        private var unlinked = false

        fun recognizes(address: SourceAddress, stack: ItemStack): Boolean = try {
            !unlinked && !stack.isEmpty && accepts(address, stack)
        } catch (failure: Throwable) {
            if (failure !is Exception && failure !is LinkageError) throw failure
            if (failure is LinkageError) unlinked = true
            if (!failed) {
                failed = true
                LogUtils.getLogger().warn("Could not recognize carried source for {}", family, failure)
            }
            false
        }
    }

    private val containers = linkedMapOf<ResourceLocation, Binding>()

    @Synchronized fun register(
        family: ResourceLocation,
        moduleType: String,
        accepts: (SourceAddress, ItemStack) -> Boolean,
        presentations: Map<ResourceLocation, ClientCarriedPresentation>,
    ) {
        require(presentations.isNotEmpty() && presentations.values.all { it.variants.isNotEmpty() })
        require(family !in containers)
        containers[family] = Binding(family, moduleType, accepts, presentations.toMap())
    }

    @Synchronized internal fun binding(family: ResourceLocation): Binding? = containers[family]
    @Synchronized internal fun registeredModule(id: String): Boolean = containers.values.any { it.moduleType == id }

    internal fun candidate(address: SourceAddress, stack: ItemStack): Binding? =
        synchronized(this) { containers.values.toList() }.singleOrNull { it.recognizes(address, stack) }
}
