package org.jesusos.phoneagent;

import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.CharacterStyle;
import android.text.style.ParagraphStyle;
import android.text.style.SuggestionSpan;
import android.text.style.UnderlineSpan;

/** Accessibility replaces the whole editor with a String, even for a selected range. */
final class DraftFormatting {
    private DraftFormatting() {}

    static boolean plain(CharSequence text) {
        if (!(text instanceof Spanned)) return true;
        Spanned spans = (Spanned) text;
        if (spans.getSpans(0, text.length(), ParagraphStyle.class).length != 0) return false;
        for (CharacterStyle style : spans.getSpans(0, text.length(), CharacterStyle.class)) {
            if (style instanceof SuggestionSpan) continue;
            // LatinIME decorates the word being composed. A permanent underline or
            // highlight, or any other character formatting, belongs to the document.
            if ((spans.getSpanFlags(style) & Spanned.SPAN_COMPOSING) != 0
                    && (style instanceof UnderlineSpan || style instanceof BackgroundColorSpan))
                continue;
            return false;
        }
        return true;
    }
}
