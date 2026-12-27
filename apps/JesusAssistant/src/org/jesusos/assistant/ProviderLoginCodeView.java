package org.jesusos.assistant;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/**
 * Shows the sign-in code on the phone's own display. Its surface is secure, so screenshots,
 * recordings and mirrors get a black box, while the instructions around it stay readable there.
 */
public final class ProviderLoginCodeView extends SurfaceView implements SurfaceHolder.Callback {
    private static final float TEXT_SP = 28;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private String code = "";
    private boolean ready;

    public ProviderLoginCodeView(Context context, AttributeSet attrs) {
        super(context, attrs);
        // Only counts before the window is attached, so this view is never made insecure.
        setSecure(true);
        paint.setColor(context.getColor(R.color.jos_text));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.MONOSPACE);
        getHolder().addCallback(this);
    }

    void setCode(String next) {
        if (code.equals(next)) return;
        code = next;
        draw();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {}

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        ready = true;
        draw();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        ready = false;
    }

    private void draw() {
        if (!ready) return;
        Canvas canvas = getHolder().lockCanvas();
        if (canvas == null) return;
        try {
            canvas.drawColor(getContext().getColor(R.color.jos_card));
            float size =
                    TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP,
                            TEXT_SP,
                            getResources().getDisplayMetrics());
            paint.setTextSize(size);
            // A long code or a large font must not lose characters at the edges.
            float width = paint.measureText(code), room = canvas.getWidth() * 0.94f;
            if (width > room) paint.setTextSize(size * room / width);
            float middle = (canvas.getHeight() - paint.ascent() - paint.descent()) / 2;
            canvas.drawText(code, canvas.getWidth() / 2f, middle, paint);
        } finally {
            getHolder().unlockCanvasAndPost(canvas);
        }
    }
}
