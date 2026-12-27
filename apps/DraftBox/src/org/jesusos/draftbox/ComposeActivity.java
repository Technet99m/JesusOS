package org.jesusos.draftbox;

import android.app.Activity;
import android.os.Bundle;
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
        recipient = Recipient.find(getIntent().getStringExtra(RECIPIENT));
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
        if (state != null) return; // Android restores the text after a rotation.
        try {
            message.setText(drafts.read(recipient));
            message.setSelection(message.length());
        } catch (IOException e) {
            // Leave without saving, so the unreadable draft isn't replaced by an empty one.
            message = null;
            Toast.makeText(this, R.string.not_read, Toast.LENGTH_LONG).show();
            finish();
        }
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
