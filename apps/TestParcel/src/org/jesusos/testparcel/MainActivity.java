package org.jesusos.testparcel;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Shows Ready until the button is tapped, then the result chosen by the build variant. */
public final class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        TextView status = findViewById(R.id.status);
        findViewById(R.id.track).setOnClickListener(view -> status.setText(R.string.tracked));
    }
}
