package com.nullsora.latticeui.client.host;

import net.minecraft.util.FormattedCharSequence;
import java.util.List;

/** Ordinary client-only bridge for removing a queued tooltip without clearing foreign widgets. */
public interface SharedOverlayTooltipAccess {
    void latticeui$discardSharedTooltip(List<FormattedCharSequence> tooltip);
}
