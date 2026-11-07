package com.nullsora.latticeui.client.extensions.settings

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.client.storage.layout.LayoutStore

/** A live extension capability binds the exact model identity and thread. The writer only
 * stages candidate data; successful disk commit precedes publishing a new settings value. */
fun LayoutStore.settingsPort(session: LayoutSession, instanceId: String): ModuleSettingsPort? {
    if (!tracks(session) || session.isClosed) return null
    val instance = session.instanceById(instanceId) ?: return null
    val ownerThread = Thread.currentThread()
    return object : ModuleSettingsPort {
        override fun snapshot(): ModuleSettingsSnapshot? =
            if (Thread.currentThread() === ownerThread && !session.isClosed && session.instanceById(instanceId) === instance)
                ModuleSettingsSnapshot(instance.settings, instance.settingsRevision) else null

        override fun submit(expectedRevision: Long, schemaVersion: Int, values: Map<String, *>): SettingsCommitResult {
            fun rejected(reason: SettingsFailure) = SettingsCommitResult.Rejected(SettingsError(reason))
            if (Thread.currentThread() !== ownerThread) return rejected(SettingsFailure.WRONG_THREAD)
            if (session.isClosed || session.instanceById(instanceId) !== instance || instance.settingsRevision != expectedRevision ||
                instance.settingsRevision == Long.MAX_VALUE) return rejected(SettingsFailure.STALE_INSTANCE)
            if (!writable(session)) return rejected(SettingsFailure.READ_ONLY)
            val validation = instance.type.definition.settings.validate(schemaVersion, values)
            if (validation is SettingsValidation.Invalid) return SettingsCommitResult.Rejected(validation.error)
            val candidate = (validation as SettingsValidation.Valid).settings
            if (!saveSettings(session, instanceId, candidate)) return rejected(SettingsFailure.SAVE_FAILED)
            if (candidate == instance.settings) return SettingsCommitResult.Unchanged(requireNotNull(snapshot()))
            instance.settings = candidate
            instance.settingsRevision++
            return SettingsCommitResult.Applied(requireNotNull(snapshot()))
        }
    }
}
