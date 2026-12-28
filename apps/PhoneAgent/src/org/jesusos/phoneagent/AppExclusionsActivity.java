package org.jesusos.phoneagent;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.style.TextAppearanceSpan;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.Map;

/** Per-app controls opened by the built-in assistant. No choice comes from the intent. */
public final class AppExclusionsActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!Access.builtIn(this) || !fromAssistant()) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.app_exclusions);
        findViewById(R.id.apps_page)
                .setOnApplyWindowInsetsListener(
                        (v, insets) -> {
                            Insets bars =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
                                                    | WindowInsets.Type.displayCutout());
                            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                            return WindowInsets.CONSUMED;
                        });
        findViewById(R.id.apps_done).setOnClickListener(v -> finish());
        new Thread(
                        () -> {
                            Map<String, String> apps = AppCatalog.listAll(this);
                            runOnUiThread(() -> showApps(apps));
                        },
                        "Phone Use apps")
                .start();
    }

    private boolean fromAssistant() {
        if (!Access.ASSISTANT.equals(getCallingPackage())) return false;
        try {
            return Access.assistant(this, getPackageManager().getPackageUid(Access.ASSISTANT, 0));
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int covered =
                MotionEvent.FLAG_WINDOW_IS_OBSCURED | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
        return (event.getFlags() & covered) != 0 || super.dispatchTouchEvent(event);
    }

    private void showApps(Map<String, String> apps) {
        if (isFinishing() || isDestroyed()) return;
        TextView message = findViewById(R.id.apps_message);
        if (apps.isEmpty()) {
            message.setText(R.string.apps_empty);
            return;
        }
        message.setVisibility(View.GONE);
        ListView list = findViewById(R.id.apps_list);
        list.setAdapter(
                new ArrayAdapter<String>(
                        this, R.layout.app_access_row, List.copyOf(apps.keySet())) {
                    @Override
                    public View getView(int position, View row, ViewGroup parent) {
                        Switch toggle = (Switch) super.getView(position, row, parent);
                        String name = getItem(position);
                        bind(toggle, name, apps.get(name));
                        return toggle;
                    }
                });
    }

    private void bind(Switch toggle, String name, String label) {
        SpannableString text = new SpannableString(label + "\n" + name);
        text.setSpan(
                new TextAppearanceSpan(this, R.style.JosText_Label),
                label.length() + 1,
                text.length(),
                0);
        toggle.setText(text);
        // Rebinding a recycled row must never change the previous app's setting.
        toggle.setOnCheckedChangeListener(null);
        toggle.setChecked(!AppExclusions.denied(this, name));
        toggle.setOnCheckedChangeListener(
                (button, allowed) -> {
                    if (!hasWindowFocus()) {
                        button.setChecked(!AppExclusions.denied(this, name));
                    } else if (!AppExclusions.setDenied(this, name, !allowed)) {
                        Toast.makeText(this, R.string.apps_save_failed, Toast.LENGTH_LONG).show();
                    }
                });
    }
}
