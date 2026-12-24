package com.nullsora.latticeui.layout

import com.google.gson.JsonObject
import com.nullsora.latticeui.api.ModuleSettings
import com.nullsora.latticeui.api.ModuleTitleDisplay

/** Committed record shared by layout transactions and storage. Dormant definitions retain
 * their raw record; no file, native environment or live settings capability is owned here. */
internal data class SavedModule(
    val typeId: String,
    val instanceId: String,
    val offset: GridOffset,
    val anchor: LayoutAnchor,
    val size: ModuleSize,
    val variantId: String? = null,
    val original: JsonObject? = null,
    val settings: ModuleSettings? = null,
    val titleDisplay: ModuleTitleDisplay? = null,
    /** Shared starting state, never overwritten by personal changes. */
    val initialStack: Int? = null,
    val alwaysOnTop: Boolean = false,
)
