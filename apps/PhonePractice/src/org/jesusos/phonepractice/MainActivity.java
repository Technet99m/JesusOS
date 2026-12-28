package org.jesusos.phonepractice;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;

import java.security.SecureRandom;
import java.util.ArrayList;

/** Shows a new list on every fresh launch. The test driver can seed one code and the mode. */
public final class MainActivity extends Activity {
    private static final int ROW_DP = 84;

    private ArrayList<String> names;
    private ArrayList<String> codes;
    private String mode;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null) {
            // Written only by PracticeSetup in Phone agent tests.
            SharedPreferences seed = getSharedPreferences("seed", MODE_PRIVATE);
            mode = seed.getString("mode", "semantic");
            Destinations fresh =
                    new Destinations(seed.getString("target", null), new SecureRandom());
            names = fresh.names;
            codes = fresh.codes;
        } else {
            mode = state.getString("mode");
            names = state.getStringArrayList("names");
            codes = state.getStringArrayList("codes");
        }
        setContentView(R.layout.list);
        ListView list = findViewById(R.id.destinations);
        // The rows handle their own taps.
        list.setItemsCanFocus(true);
        list.setAdapter(new Rows());
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("mode", mode);
        state.putStringArrayList("names", names);
        state.putStringArrayList("codes", codes);
    }

    private void open(int position) {
        startActivity(
                new Intent(this, DestinationActivity.class)
                        .putExtra("name", names.get(position))
                        .putExtra("code", codes.get(position))
                        .putExtra("dialog", "dialog".equals(mode))
                        .putExtra("secure", "secure".equals(mode)));
    }

    private CharSequence label(int position) {
        String name = names.get(position);
        SpannableString label =
                new SpannableString(
                        name + "\n" + getString(R.string.code_line, codes.get(position)));
        int split = name.length();
        label.setSpan(new StyleSpan(Typeface.BOLD), 0, split, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(
                new AbsoluteSizeSpan(16, true),
                split,
                label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(
                new ForegroundColorSpan(getColor(R.color.muted)),
                split,
                label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class Rows extends BaseAdapter {
        @Override
        public int getCount() {
            return codes.size();
        }

        @Override
        public Object getItem(int position) {
            return codes.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            View row = recycled;
            if ("visual".equals(mode)) {
                if (row == null) row = new PixelRow(MainActivity.this);
                ((PixelRow) row).show(position, label(position));
            } else {
                if (row == null) row = button();
                ((Button) row).setText(label(position));
            }
            if (recycled == null) {
                row.setId(R.id.destination);
                row.setBackgroundResource(R.drawable.row);
                row.setPadding(dp(20), 0, dp(20), 0);
                row.setLayoutParams(
                        new AbsListView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, dp(ROW_DP)));
            }
            row.setOnClickListener(view -> open(position));
            return row;
        }

        private Button button() {
            Button button = new Button(MainActivity.this);
            button.setAllCaps(false);
            button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            button.setStateListAnimator(null);
            button.setTextColor(getColor(R.color.ink));
            button.setTextSize(PixelRow.TEXT_SP);
            button.setTypeface(Typeface.DEFAULT);
            return button;
        }
    }
}
