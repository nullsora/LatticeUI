package com.nullsora.latticeui.api

/** Shared host context. It neither opens a client layout nor grants server access. */
enum class LayoutKind(val fileId: String) {
    BACKPACK("backpack"),
    SHARED_OVERLAY("shared_overlay"),
}
