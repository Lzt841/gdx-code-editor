package com.lzt841.editor.internal;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.utils.Align;

/** Shared implementation detail for literal provider text. Not an extension API. */
public final class LiteralTextLayout {
    private LiteralTextLayout() { }

    /** Lays out a source range without interpreting a shared UI font's colour markup. */
    public static void setText(GlyphLayout layout, BitmapFont font, String text, int start, int end) {
        BitmapFont.BitmapFontData data = font.getData();
        boolean markup = data.markupEnabled;
        data.markupEnabled = false;
        try {
            layout.setText(font, text, start, end, Color.WHITE, 0f, Align.left, false, null);
        } finally {
            data.markupEnabled = markup;
        }
    }

    /** Counts drawable glyphs, matching BitmapFontData.getGlyphs with markup disabled. */
    public static int glyphIndex(BitmapFont font, String text, int start, int end) {
        int count = 0;
        BitmapFont.BitmapFontData data = font.getData();
        for (int at = start; at < end; at++) {
            char ch = text.charAt(at);
            if (ch != '\r' && (data.getGlyph(ch) != null || data.missingGlyph != null)) count++;
        }
        return count;
    }

    public static int floorBoundary(String text, int offset) {
        if (offset > 0 && offset < text.length() && Character.isLowSurrogate(text.charAt(offset))
            && Character.isHighSurrogate(text.charAt(offset - 1))) return offset - 1;
        return offset;
    }

    public static int ceilBoundary(String text, int offset) {
        return floorBoundary(text, offset) != offset ? offset + 1 : offset;
    }

    /**
     * Largest code point boundary that fits a single row. Exponential probes limit measurement to the
     * current row, followed by a binary search; a narrow row never measures the whole remaining document.
     * Returns start when even the first code point cannot fit.
     */
    public static int fittingEnd(BitmapFont font, String text, int start, int end, float width, GlyphLayout scratch) {
        if (start == end || width < 0f) return start;
        int fit = start, step = 16;
        int high;
        while (true) {
            high = ceilBoundary(text, start + Math.min(step, end - start));
            setText(scratch, font, text, start, high);
            if (scratch.width > width) break;
            fit = high;
            if (fit == end) return end;
            step = (int) Math.min((long) end - start, (long) step * 2);
        }
        while (fit < high) {
            int middle = ceilBoundary(text, fit + (high - fit) / 2);
            if (middle <= fit || middle >= high) break;
            setText(scratch, font, text, start, middle);
            if (scratch.width <= width) fit = middle;
            else high = middle;
        }
        return fit;
    }
}
