/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.view;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class ViewTreeObserver {
    public interface OnPreDrawListener {
        boolean onPreDraw();
    }

    private final List<OnPreDrawListener> listeners = new CopyOnWriteArrayList<>();

    public boolean isAlive() {
        return true;
    }

    public void addOnPreDrawListener(OnPreDrawListener listener) {
        listeners.add(listener);
    }

    public void removeOnPreDrawListener(OnPreDrawListener listener) {
        listeners.remove(listener);
    }

    /** Draws a frame. */
    public void draw() {
        for (OnPreDrawListener listener : listeners)
            if (!listener.onPreDraw()) throw new AssertionError("Frame held back");
    }

    public int size() {
        return listeners.size();
    }
}
