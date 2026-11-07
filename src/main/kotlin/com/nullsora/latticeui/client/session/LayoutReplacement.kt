package com.nullsora.latticeui.client.session
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.layout.PreparedLayoutImport

import com.mojang.logging.LogUtils
import com.nullsora.latticeui.layout.*

/** Live replacement owns exact instance rollback; the writer owns the joint file commit. */
fun LayoutStore.resetLayout(session: LayoutSession): Boolean {
    if (!writable(session)) return false
    val checkpoint = session.checkpoint()
    try {
        session.resetToDefaultLayout()
        val saved = commitReplacement(session)
        if (!saved) session.restore(checkpoint)
        return saved
    } catch (exception: Exception) {
        session.restore(checkpoint)
        LogUtils.getLogger().warn("Could not reset LatticeUI layout; original preserved", exception)
        return false
    }
}

fun LayoutStore.importLayout(session: LayoutSession, fileName: String): LayoutTransferResult {
    val prepared = readImport(session, fileName)
    if (prepared is PreparedLayoutImport.Failed) return LayoutTransferResult.Failed(prepared.reason)
    prepared as PreparedLayoutImport.Ready
    val checkpoint = session.checkpoint()
    try {
        session.loadSaved(prepared.modules, prepared.nextNumber)
        session.clearCarriedContainerPositionHistory()
        session.markTransferred(checkpoint.revision)
        // Even an identical import verifies the destination under the writer's locks.
        if (!commitReplacement(session)) {
            session.restore(checkpoint)
            return LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED)
        }
        return LayoutTransferResult.Imported(prepared.modules.size, prepared.ignoredCount, prepared.ignoredTypeIds)
    } catch (exception: Exception) {
        session.restore(checkpoint)
        LogUtils.getLogger().warn("Could not apply LatticeUI transfer {}; original preserved", fileName, exception)
        return LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED)
    }
}
