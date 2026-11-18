package com.nullsora.latticeui.api.client

import net.minecraft.client.gui.screens.Screen
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Predicate

/** Reports an already focused native text editor which does not appear in Screen.focused. */
object ClientNativeTextFocus {
    private val readers = CopyOnWriteArrayList<Predicate<Screen>>()

    /** The reader must be passive. Close the registration when its client runtime retires. */
    @JvmStatic fun register(reader: Predicate<Screen>): AutoCloseable {
        val scoped = Predicate<Screen>(reader::test)
        readers.add(scoped)
        return AutoCloseable { readers.remove(scoped) }
    }

    internal fun ownsKeyboard(screen: Screen): Boolean {
        if (readers.isEmpty() || ClientHostPresentation.activeKind(screen) == null) return false
        return readers.any { reader ->
            try { reader.test(screen) }
            catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                readers.remove(reader)
                System.getLogger("LatticeUI native text focus").log(System.Logger.Level.WARNING,
                    "Retired a failing native text focus reader", failure)
                false
            }
        } && ClientHostPresentation.activeKind(screen) != null
    }
}
