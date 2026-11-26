package com.nullsora.latticeui.shared.menu;

/** Opt-in callback on the real native list, installed once by its owner. */
public interface GuardedCellList<E> {
    void latticeui$guard(Guard<E> guard);
    boolean latticeui$isGuarded();

    @FunctionalInterface
    interface Guard<E> {
        /** A null replacement indicates a structural change on a resizable list. */
        void beforeChange(int index, E replacement);
    }
}
