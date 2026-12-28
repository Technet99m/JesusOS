/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.content;

public class Intent {
    private final String action;

    public Intent(String action) {
        this.action = action;
    }

    public Intent setComponent(ComponentName component) {
        return this;
    }

    public String getAction() {
        return action;
    }
}
