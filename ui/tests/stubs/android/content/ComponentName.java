/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package android.content;

public final class ComponentName {
    private final String name;

    public ComponentName(String pkg, String name) {
        this.name = name;
    }

    public ComponentName(Context context, Class<?> type) {
        this.name = type.getName();
    }

    public String getPackageName() {
        return name.substring(0, name.lastIndexOf('.'));
    }

    public String getClassName() {
        return name;
    }
}
