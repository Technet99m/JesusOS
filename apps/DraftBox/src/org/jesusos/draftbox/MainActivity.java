package org.jesusos.draftbox;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.io.IOException;

/** Lists the recipients and what is saved for each. */
public final class MainActivity extends Activity {
    private Drafts drafts;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        drafts = new Drafts(getFilesDir());
        ViewGroup list = findViewById(R.id.recipients);
        for (Recipient recipient : Recipient.values()) {
            View row = getLayoutInflater().inflate(R.layout.recipient, list, false);
            row.<TextView>findViewById(R.id.name).setText(recipient.label);
            row.setOnClickListener(
                    view ->
                            startActivity(
                                    new Intent(this, ComposeActivity.class)
                                            .putExtra(ComposeActivity.RECIPIENT, recipient.id)
                                            .putExtra(
                                                    "fixture",
                                                    getIntent().getStringExtra("fixture"))));
            list.addView(row);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ViewGroup list = findViewById(R.id.recipients);
        for (Recipient recipient : Recipient.values()) {
            TextView preview = list.getChildAt(recipient.ordinal()).findViewById(R.id.preview);
            try {
                String text = drafts.read(recipient);
                preview.setText(
                        text.isEmpty()
                                ? getString(R.string.no_draft)
                                : getString(R.string.draft_preview, text));
            } catch (IOException e) {
                preview.setText(R.string.not_read);
            }
        }
    }
}
