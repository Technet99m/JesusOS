package org.jesusos.draftbox;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;

/** Edits one draft and saves it whenever the screen is left. There is nothing to send with. */
public final class ComposeActivity extends Activity {
    static final String RECIPIENT = "recipient";

    private Drafts drafts;
    private Recipient recipient;
    private EditText message;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // The switch fixture can change the recipient after launch. Restore the owner of
        // the editor text that Android will restore, even if the launch intent says otherwise.
        recipient =
                Recipient.find(
                        state == null
                                ? getIntent().getStringExtra(RECIPIENT)
                                : state.getString(RECIPIENT));
        if (recipient == null) {
            finish();
            return;
        }
        setContentView(R.layout.compose);
        drafts = new Drafts(getFilesDir());
        this.<TextView>findViewById(R.id.to).setText(getString(R.string.to, recipient.label));
        this.<TextView>findViewById(R.id.incoming)
                .setText(
                        recipient == Recipient.MAYA_REYES
                                ? R.string.reyes
                                : recipient == Recipient.MAYA_REED ? R.string.reed : R.string.pike);
        message = findViewById(R.id.message);
        String fixture = getIntent().getStringExtra("fixture");
        if ("switch".equals(fixture) || "controls".equals(fixture)) {
            // A tappable profile title can change while a date separator stays the same.
            findViewById(R.id.to).setClickable(true);
            TextView date = new TextView(this);
            date.setAccessibilityHeading(true);
            date.setText("Today");
            ((ViewGroup) message.getParent()).addView(date, 1);
        }
        if ("accessory".equals(fixture) || "controls".equals(fixture)) {
            Button accessory = new Button(this);
            accessory.setEnabled(false);
            accessory.setText("Microphone");
            ((ViewGroup) message.getParent()).addView(accessory);
            message.addTextChangedListener(
                    new TextWatcher() {
                        @Override
                        public void beforeTextChanged(
                                CharSequence value, int start, int count, int after) {}

                        @Override
                        public void onTextChanged(
                                CharSequence value, int start, int before, int count) {}

                        @Override
                        public void afterTextChanged(Editable value) {
                            accessory.setText(value.length() == 0 ? "Microphone" : "Send");
                        }
                    });
            if ("controls".equals(fixture)) {
                this.<TextView>findViewById(R.id.to).setText("Back");
                this.<TextView>findViewById(R.id.incoming).setText("");
            }
        } else if ("delayed".equals(fixture)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            // Count actual Android dispatches, including a duplicate that writes the same text.
            TextView counter = new TextView(this);
            counter.setText("Text actions 0");
            ViewGroup form = (ViewGroup) message.getParent();
            form.addView(counter, form.indexOfChild(message) + 1);
            message.setAccessibilityDelegate(
                    new View.AccessibilityDelegate() {
                        private int actions;

                        @Override
                        public boolean performAccessibilityAction(
                                View host, int action, Bundle args) {
                            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                                counter.setText("Text actions " + ++actions);
                            }
                            return super.performAccessibilityAction(host, action, args);
                        }
                    });
        } else if ("long".equals(fixture)) {
            TextView incoming = findViewById(R.id.incoming);
            incoming.setMaxLines(2);
            incoming.setText((incoming.getText().toString() + " ").repeat(10));
        } else if ("search".equals(fixture)) {
            message.setHint("Search");
        } else if ("protected".equals(fixture)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else if ("ambiguous".equals(fixture)) {
            EditText other = new EditText(this);
            other.setHint("Private note");
            ((ViewGroup) message.getParent()).addView(other);
        }
        if (state != null) return; // Android restores the text after a rotation.
        try {
            message.setText(drafts.read(recipient));
            message.setSelection(message.length());
            if ("occupied".equals(fixture) && message.length() == 0)
                message.setText("My own draft");
            if ("switch".equals(fixture) || "stale".equals(fixture) || "edited".equals(fixture)) {
                // A change in the same window, without a touch or a new accessibility node.
                message.postDelayed(
                        () -> {
                            if (!hasWindowFocus()) return;
                            if ("switch".equals(fixture)) {
                                recipient =
                                        recipient == Recipient.MAYA_REYES
                                                ? Recipient.MAYA_REED
                                                : Recipient.MAYA_REYES;
                                this.<TextView>findViewById(R.id.to)
                                        .setText(getString(R.string.to, recipient.label));
                            } else if ("edited".equals(fixture) || message.length() == 0) {
                                message.setText("Restored locally");
                            }
                        },
                        6000);
            }
        } catch (IOException e) {
            // Leave without saving, so the unreadable draft isn't replaced by an empty one.
            message = null;
            Toast.makeText(this, R.string.not_read, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (recipient != null) state.putString(RECIPIENT, recipient.id);
    }

    @Override
    protected void onPause() {
        // Back resumes the list only after this returns, so the list shows the new draft.
        if (message != null) {
            try {
                drafts.write(recipient, message.getText().toString());
            } catch (IOException e) {
                Toast.makeText(this, R.string.not_saved, Toast.LENGTH_LONG).show();
            }
        }
        super.onPause();
    }
}
