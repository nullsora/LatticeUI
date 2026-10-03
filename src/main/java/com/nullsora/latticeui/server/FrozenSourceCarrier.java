package com.nullsora.latticeui.server;

/** Ephemeral native-stack guard, never a serialized item marker or an access capability. */
public interface FrozenSourceCarrier {
    CarriedContainerAccess.FrozenSourceGuard latticeui$getFrozenSource();
    void latticeui$setFrozenSource(CarriedContainerAccess.FrozenSourceGuard guard);
}
