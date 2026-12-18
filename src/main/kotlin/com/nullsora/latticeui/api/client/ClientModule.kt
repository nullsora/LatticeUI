package com.nullsora.latticeui.api.client

import com.nullsora.latticeui.api.ModuleSettingsPort
import com.nullsora.latticeui.api.ModuleSettingsSnapshot
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverArea
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverPart
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryPort
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import net.minecraft.client.gui.GuiGraphics

fun interface ClientModuleFactory {
    fun create(context: ModuleClientContext): ClientModule
}

/** Local presentation only, retained for this instance in this host. Do not keep a context,
 * inventory, subscription, native snapshot or pending input here. Never serialized. */
interface ModuleMinimizedState {
    val taskbarLabel: String? get() = null
}

/** One expanded instance in one host lifetime; rendering never initiates queries or saves. */
interface ClientModule : AutoCloseable {
    /** Called after revocation, before RETIRED and close, for an intentional minimize only. */
    fun saveMinimizedState(): ModuleMinimizedState? = null
    /** Called on a new expanded lifetime before its first tick. Reacquire any live data. */
    fun restoreMinimizedState(state: ModuleMinimizedState) {}
    fun tick(state: ModuleClientSnapshot) {}
    fun render(frame: ModuleRenderFrame)
    /** Uses the same module-local origin as render/input, clipped to the published hover area. */
    fun renderInventoryHover(frame: ModuleRenderFrame, area: ModuleInventoryHoverArea, part: ModuleInventoryHoverPart) {}
    fun input(event: ModuleInput): ModuleInputReply = ModuleInputReply()
    /** An unfocused pointer capture was revoked without a release or a content invalidation. */
    fun pointerCaptureCancelled() {}
    fun invalidated(reason: ModuleInvalidation) {}
    override fun close() {}
}

/** Core-owned, revocable capabilities. Neither instance identity nor generation grants access. */
interface ModuleClientContext {
    val instanceId: String
    val typeId: String
    val kind: LayoutKind
    val generation: Long
    val settings: ModuleSettingsPort
    val commands: HostCommandPort
    val inventory: ModuleInventoryPort? get() = null
    fun snapshot(): ModuleClientSnapshot?
    fun invalidateContent(): Boolean
    fun openNativePage(open: Runnable): PageOpenResult
}

data class ModuleClientSnapshot(
    val width: Int,
    val height: Int,
    val mode: LayoutMode,
    val settings: ModuleSettingsSnapshot,
    val contentRevision: Long,
    val focus: ModuleFocus,
    /**
     * Shared core-dispatch token for this client tick, advancing even while gameplay is paused.
     * Pure local scheduling, not gameTime/guiTicks, a result revision, or authority. Providers can
     * advance a shared query engine once with this token before reading per-instance results.
     */
    val clientTick: Long,
    /** The current live instance arrangement, not the definition's default. */
    val variantId: String?,
    /** Presentation only. Temporary module editing can show content without granting USE input. */
    val contentVisible: Boolean = mode == LayoutMode.USE,
)

enum class ModuleFocus { NONE, KEYBOARD, TEXT }
enum class ModuleFocusRequest { KEEP, CLEAR, KEYBOARD, TEXT }
enum class ModuleFocusChange { ORDINARY, CANCELLED }
enum class ModuleInvalidation { CONTENT_CHANGED, GEOMETRY_CHANGED, MODE_CHANGED, INPUT_CANCELLED, RETIRED }

data class ModuleInputReply(
    val consumed: Boolean = false,
    val focus: ModuleFocusRequest = ModuleFocusRequest.KEEP,
    /** Only the current actual PointerPressed button can be captured. */
    val capturePointer: Boolean = false,
)

/** Coordinates delivered to a provider are local GUI coordinates, with exclusive right/bottom. */
sealed interface ModuleInput {
    data class PointerPressed(val x: Double, val y: Double, val button: Int, val modifiers: Int) : ModuleInput
    data class PointerReleased(val x: Double, val y: Double, val button: Int, val modifiers: Int) : ModuleInput
    /** The host matched both ends of a click on the same currently projected slot control. */
    data class SlotControlActivated(val generation: Long, val key: String) : ModuleInput
    data class PointerDragged(
        val x: Double, val y: Double, val button: Int,
        val dragX: Double, val dragY: Double, val modifiers: Int,
    ) : ModuleInput
    data class Scrolled(val x: Double, val y: Double, val scrollX: Double, val scrollY: Double, val modifiers: Int) : ModuleInput
    /** Current effective pointer in this module, null when outside/covered; never a cached render hover. */
    data class KeyPressed(val keyCode: Int, val scanCode: Int, val modifiers: Int, val pointer: ModulePointer? = null) : ModuleInput
    data class KeyReleased(val keyCode: Int, val scanCode: Int, val modifiers: Int) : ModuleInput
    data class CharacterTyped(val character: Char, val modifiers: Int) : ModuleInput
    /** A notification, never a fresh user action authorizing a command or native-page opening. */
    data class FocusChanged(val focus: ModuleFocus, val reason: ModuleFocusChange) : ModuleInput
}

data class ModulePointer(val x: Double, val y: Double)

fun interface ModuleTooltip {
    /** Screen GUI coordinates, no module translation or content scissor. Do not retain graphics. */
    fun render(gui: GuiGraphics)
}

/** Graphics and tooltip requests are borrowed for this frame only, never retained by a provider. */
class ModuleRenderFrame internal constructor(
    private val graphics: () -> GuiGraphics,
    val state: ModuleClientSnapshot,
    val mouseX: Double,
    val mouseY: Double,
    val partialTick: Float,
    val hovered: Boolean,
    private val requestTooltip: (ModuleTooltip) -> Boolean,
    /** Use these screen coordinates for native tooltip positioning in the delayed callback. */
    val screenMouseX: Double = mouseX,
    val screenMouseY: Double = mouseY,
) {
    val gui: GuiGraphics get() = graphics()
    /** Host revalidates the owner and content before drawing once in its tooltip stage. */
    fun tooltip(draw: ModuleTooltip): Boolean = requestTooltip(draw)
}

enum class PageOpenRejection { STALE_CONTEXT, WRONG_THREAD, NOT_USER_INPUT, EDIT, HOST_BUSY }
sealed interface PageOpenResult {
    data object Opened : PageOpenResult
    data object NotOpened : PageOpenResult
    data class Rejected(val reason: PageOpenRejection) : PageOpenResult
    data object Failed : PageOpenResult
}
