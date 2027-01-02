/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.gallery;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowInsets;

/** Shows one pattern: {@code am start -n org.jesusos.gallery/.GalleryActivity --es state review}. */
public final class GalleryActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        String state = getIntent().getStringExtra("state");
        if (state == null) state = "compose";
        int layout = switch (state) {
            case "review" -> R.layout.review;
            case "pending" -> R.layout.pending;
            case "reply" -> R.layout.reply;
            case "error" -> R.layout.error;
            case "overlay" -> R.layout.overlay;
            case "testing" -> R.layout.testing;
            case "controls" -> R.layout.controls;
            case "fast_ask" -> R.layout.fast_ask;
            case "fast_answer" -> R.layout.fast_answer;
            default -> R.layout.compose;
        };
        setContentView(layout);
        findViewById(android.R.id.content).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
    }
}
