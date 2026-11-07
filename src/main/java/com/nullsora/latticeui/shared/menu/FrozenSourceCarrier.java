package com.nullsora.latticeui.shared.menu;

/** Ephemeral native-stack guard, never a serialized item marker or an access capability. */
public interface FrozenSourceCarrier {
    interface Guard { void beforeCount(int count); }
    Guard latticeui$getFrozenSource();
    void latticeui$setFrozenSource(Guard guard);
}
