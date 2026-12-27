package org.jesusos.jellyselectiontests;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;

/**
 * Shows a made-up shipping card for the assistant to look at. The host picks five random digits for
 * each run and passes them as the {@code code} extra. They are only ever drawn as pixels, so an
 * assistant can't read them from the title, the accessibility tree or Android's assist data.
 */
public final class ParcelActivity extends Activity {
    private static final String CODE = "code";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent launch = getIntent();
        if (launch.getBooleanExtra("protected", false))
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        String code = launch.getStringExtra(CODE);
        // Android gives the assistant a copy of this intent, including its extras.
        Intent clean = new Intent(launch);
        clean.removeExtra(CODE);
        setIntent(clean);
        if (code == null || !code.matches("[0-9]{5}")) {
            finish();
            return;
        }
        setContentView(new Card(this, code));
    }

    private static final class Card extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String code;

        Card(Context context, String code) {
            super(context);
            this.code = code;
            setBackgroundColor(Color.WHITE);
            setForceDarkAllowed(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            setImportantForContentCapture(IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float width = Math.min(getWidth() * 0.88f, getHeight() * 0.8f);
            float height = width * 0.8f;
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;

            paint.setColor(Color.BLACK);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(width * 0.012f);
            canvas.drawRect(x - width / 2, y - height / 2, x + width / 2, y + height / 2, paint);
            canvas.drawLine(
                    x - width / 2, y - height * 0.24f, x + width / 2, y - height * 0.24f, paint);

            // The digits must stay the only number on the card.
            paint.setStyle(Paint.Style.FILL);
            line(canvas, "SAMPLE PARCEL", x, y - height * 0.37f, width * 0.08f, true);
            line(canvas, "Pickup code", x, y - height * 0.15f, width * 0.055f, false);
            line(canvas, code, x, y + height * 0.06f, width * 0.27f, true);
            line(canvas, "Not a real shipment", x, y + height * 0.38f, width * 0.055f, false);
        }

        /** Draws one line of text centered on this point. */
        private void line(Canvas canvas, String text, float x, float y, float size, boolean bold) {
            paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(size);
            canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }
}
