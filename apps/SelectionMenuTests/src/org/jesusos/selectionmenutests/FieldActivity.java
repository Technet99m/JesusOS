package org.jesusos.selectionmenutests;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;

/** An ordinary app screen with one framework EditText and its unmodified selection menu. */
public final class FieldActivity extends Activity {
    static final String TEXT = "Leave this alone. Chosen words only. Leave this too.";

    static volatile FieldActivity current;

    EditText field;
    int edits;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        field = new EditText(this);
        // TextView needs an ID to route the result from PROCESS_TEXT.
        field.setId(View.generateViewId());
        field.setText(TEXT);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                        edits++;
                    }

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {}
                });
        // Centered, so the menu fits above or below the field and clear of the system bars.
        FrameLayout frame = new FrameLayout(this);
        frame.addView(
                field,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER));
        setContentView(frame);
        field.requestFocus();
        current = this;
    }
}
