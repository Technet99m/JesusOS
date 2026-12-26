package org.jesusos.testtarget;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebView;
import android.widget.FrameLayout;

public final class CommentsActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout frame = new FrameLayout(this);
        frame.setFitsSystemWindows(true);
        WebView page = new WebView(this);
        page.getSettings().setAllowContentAccess(false);
        page.getSettings().setAllowFileAccess(false);
        page.getSettings().setBlockNetworkLoads(true);
        page.loadUrl("file:///android_asset/comments.html");
        frame.addView(page);
        setContentView(frame);
    }
}
