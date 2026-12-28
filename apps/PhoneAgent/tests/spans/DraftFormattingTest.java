package org.jesusos.phoneagent;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.BulletSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.SuggestionSpan;
import android.text.style.UnderlineSpan;
import java.util.Locale;

public final class DraftFormattingTest {
    public static void main(String[] args) {
        int normal = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        int composing = normal | Spanned.SPAN_COMPOSING;
        SpannableString text = new SpannableString("One\nTwo");
        check(DraftFormatting.plain(text.toString()));
        check(DraftFormatting.plain(text));
        text.setSpan(new SuggestionSpan(Locale.US, new String[] {"Too"}, 0), 4, 7, normal);
        UnderlineSpan underline = new UnderlineSpan();
        text.setSpan(underline, 4, 7, composing);
        check(DraftFormatting.plain(text));

        // The selection is in the second paragraph. Changing only the first paragraph
        // must still invalidate the previously inspected editor before a write.
        BulletSpan bullet = new BulletSpan();
        text.setSpan(bullet, 0, 4, Spanned.SPAN_PARAGRAPH);
        check(!DraftFormatting.plain(text));
        text.setSpan(bullet, 0, 4, Spanned.SPAN_PARAGRAPH | Spanned.SPAN_COMPOSING);
        check(!DraftFormatting.plain(text));
        text.removeSpan(bullet);
        check(DraftFormatting.plain(text));
        text.setSpan(underline, 4, 7, normal);
        check(!DraftFormatting.plain(text));
        text.removeSpan(underline);
        BackgroundColorSpan highlight = new BackgroundColorSpan(1);
        text.setSpan(highlight, 4, 7, normal);
        check(!DraftFormatting.plain(text));
        text.setSpan(highlight, 4, 7, composing);
        check(DraftFormatting.plain(text));
        text.setSpan(new StrikethroughSpan(), 0, 3, composing);
        check(!DraftFormatting.plain(text));
        System.out.println("Draft formatting checks passed");
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
