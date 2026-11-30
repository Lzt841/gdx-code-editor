package com.lzt841.editor.hints;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.BitmapFontCache;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.utils.Array;
import com.lzt841.editor.CodeEditor;
import com.lzt841.editor.internal.LiteralTextLayout;

/**
 * A small floating text panel, used for both hover tooltips and parameter hints.
 *
 * <p>Wraps text to a maximum width, sizes itself to the result, and can highlight one run of
 * characters — parameter hints use that to mark the active argument.
 *
 * <p>Not touchable: it must never steal clicks from the editor underneath.
 */
public class CodeHintPanel extends Actor {
    /** Visual configuration; a null drawable simply skips that layer. */
    public static class CodeHintPanelStyle {
        public BitmapFont font;
        public Drawable background;
        public Color textColor = new Color(0.85f, 0.89f, 0.94f, 1f);
        /** Colour of the highlighted run, for example the active parameter. */
        public Color highlightColor = new Color(0.37f, 0.71f, 0.99f, 1f);
        public float horizontalPadding = 8f;
        public float verticalPadding = 5f;
        public float maxWidth = 480f;
        public float lineSpacing = 2f;
        /**
         * Baseline nudge, matching {@code CodeEditorStyle.textBaselineOffset}. Fonts differ in where
         * their line height sits relative to the glyphs, so this is the one value to tweak if text
         * looks vertically off inside the panel.
         */
        public float textBaselineOffset = -6f;
    }

    private final Array<HintLine> wrappedLines = new Array<>();
    private final GlyphLayout glyphLayout = new GlyphLayout();
    private final Color drawTint = new Color(Color.WHITE);
    private final Color textTint = new Color();
    private final Color highlightTint = new Color();
    private CodeHintPanelStyle style;
    private String text = "";
    private int highlightStart = -1;
    private int highlightEnd = -1;
    private BitmapFont layoutFont;
    private float layoutScaleX, layoutScaleY, layoutLineHeight;
    private float layoutMaxWidth, layoutHorizontalPadding, layoutVerticalPadding, layoutLineSpacing;

    /**
     * A style derived from the editor's own, so a panel matches the code it floats over without any
     * extra setup. Callers that want a different accent are expected to overwrite
     * {@link CodeHintPanelStyle#textColor} and {@link CodeHintPanelStyle#highlightColor} afterwards.
     */
    public static CodeHintPanelStyle styleFrom(CodeEditor editor) {
        if (editor == null) {
            throw new IllegalArgumentException("editor must not be null");
        }
        CodeEditor.CodeEditorStyle editorStyle = editor.getStyle();
        CodeHintPanelStyle style = new CodeHintPanelStyle();
        style.font = editorStyle.font;
        style.background = editorStyle.focusedBackground != null
            ? editorStyle.focusedBackground
            : editorStyle.background;
        style.textColor.set(editorStyle.fontColor);
        style.highlightColor.set(editorStyle.keywordColor);
        style.textBaselineOffset = editorStyle.textBaselineOffset;
        return style;
    }

    public CodeHintPanel(CodeHintPanelStyle style) {
        setStyle(style);
        setVisible(false);
        setTouchable(com.badlogic.gdx.scenes.scene2d.Touchable.disabled);
    }

    /** Sets the batch to this actor's colour times {@code parentAlpha}; text colours are multiplied by it too. */
    private void applyTint(Batch batch, float parentAlpha) {
        Color color = getColor();
        drawTint.set(color.r, color.g, color.b, color.a * parentAlpha);
        batch.setColor(drawTint);
    }

    public void setStyle(CodeHintPanelStyle style) {
        if (style == null || style.font == null) {
            throw new IllegalArgumentException("CodeHintPanelStyle and its font must not be null");
        }
        this.style = style;
        rewrap();
    }

    public CodeHintPanelStyle getStyle() {
        return style;
    }

    public String getText() {
        return text;
    }

    /** Sets the text and clears any highlight. */
    public void setText(String text) {
        setText(text, -1, -1);
    }

    /**
     * Sets the text and highlights {@code [highlightStart, highlightEnd)} using source UTF-16 offsets,
     * including line separators. Highlights can span hard or soft breaks. A boundary inside a surrogate
     * pair expands to include that complete code point. Negative/reversed ranges disable highlighting.
     */
    public void setText(String text, int highlightStart, int highlightEnd) {
        String next = text == null ? "" : text;
        boolean changed = !this.text.equals(next);
        this.text = next;
        this.highlightStart = highlightStart;
        this.highlightEnd = highlightEnd;
        if (changed || layoutMetricsChanged()) rewrap();
        else updateHighlights();
    }

    public boolean isEmpty() {
        return text.isEmpty();
    }

    /**
     * Positions the panel above {@code anchorX}/{@code anchorY}, flipping below when there is no room
     * above, and keeping it inside the stage horizontally.
     *
     * @param anchorY the y the panel should sit above, typically a text row's top
     * @param flipHeight height to skip when flipping below, typically one line height
     */
    public void positionAbove(Stage stage, float anchorX, float anchorY, float flipHeight) {
        if (stage == null) {
            return;
        }
        float worldWidth = stage.getViewport().getWorldWidth();
        float worldHeight = stage.getViewport().getWorldHeight();
        float x = Math.max(0f, Math.min(anchorX, worldWidth - getWidth()));
        float above = anchorY;
        float y;
        if (above + getHeight() <= worldHeight) {
            y = above;
        } else {
            float below = anchorY - flipHeight - getHeight();
            y = below >= 0f ? below : Math.max(0f, worldHeight - getHeight());
        }
        setPosition(x, y);
    }

    /** Re-wraps the text and resizes the actor to fit. */
    private void rewrap() {
        wrappedLines.clear();
        layoutFont = style.font;
        layoutScaleX = style.font.getData().scaleX;
        layoutScaleY = style.font.getData().scaleY;
        layoutLineHeight = style.font.getLineHeight();
        layoutMaxWidth = style.maxWidth;
        layoutHorizontalPadding = style.horizontalPadding;
        layoutVerticalPadding = style.verticalPadding;
        layoutLineSpacing = style.lineSpacing;
        if (text.isEmpty()) {
            setSize(0f, 0f);
            return;
        }

        float contentLimit = Math.max(1f, style.maxWidth - style.horizontalPadding * 2f);
        int lineStart = 0;
        while (lineStart <= text.length()) {
            int lineEnd = lineStart;
            while (lineEnd < text.length() && text.charAt(lineEnd) != '\n' && text.charAt(lineEnd) != '\r') lineEnd++;
            wrapSegment(lineStart, lineEnd, contentLimit);
            if (lineEnd == text.length()) break;
            lineStart = lineEnd + 1;
            if (text.charAt(lineEnd) == '\r' && lineStart < text.length() && text.charAt(lineStart) == '\n') lineStart++;
        }

        float widest = 0f;
        for (int i = 0; i < wrappedLines.size; i++) {
            widest = Math.max(widest, wrappedLines.get(i).layout.width);
        }
        float lineHeight = style.font.getLineHeight() + style.lineSpacing;
        setSize(
            widest + style.horizontalPadding * 2f,
            wrappedLines.size * lineHeight + style.verticalPadding * 2f
        );
        updateHighlights();
    }

    /** Rebuilds cached geometry after editing style metrics or changing a shared font's scale. */
    public void invalidateLayout() {
        rewrap();
    }

    private boolean layoutMetricsChanged() {
        return layoutFont != style.font || layoutScaleX != style.font.getData().scaleX
            || layoutScaleY != style.font.getData().scaleY || layoutLineHeight != style.font.getLineHeight()
            || layoutMaxWidth != style.maxWidth || layoutHorizontalPadding != style.horizontalPadding
            || layoutVerticalPadding != style.verticalPadding || layoutLineSpacing != style.lineSpacing;
    }

    /** Greedy word wrap, preserving source offsets and whole code points. */
    private void wrapSegment(int start, int end, float limit) {
        if (start == end) {
            addLine(start, end);
            return;
        }
        while (start < end) {
            int fit = LiteralTextLayout.fittingEnd(style.font, text, start, end, limit, glyphLayout);
            int breakAt = fit;
            if (fit < end) {
                for (int at = fit - 1; at >= start; at--) {
                    if (text.charAt(at) == ' ') { breakAt = at + 1; break; }
                }
            }
            if (breakAt == start) breakAt = start + Character.charCount(text.codePointAt(start));
            addLine(start, breakAt);
            start = breakAt;
        }
    }

    private void addLine(int start, int end) {
        HintLine line = new HintLine(start, end);
        LiteralTextLayout.setText(line.layout, style.font, text, start, end);
        wrappedLines.add(line);
    }

    private void updateHighlights() {
        boolean enabled = highlightStart >= 0 && highlightEnd > highlightStart;
        int from = LiteralTextLayout.floorBoundary(text, Math.min(text.length(), Math.max(0, highlightStart)));
        int to = LiteralTextLayout.ceilBoundary(text, Math.min(text.length(), Math.max(0, highlightEnd)));
        for (HintLine line : wrappedLines) {
            line.highlightFrom = line.highlightTo = 0;
            if (enabled && from < line.end && to > line.start) {
                line.highlightFrom = LiteralTextLayout.glyphIndex(style.font, text, line.start, Math.max(line.start, from));
                line.highlightTo = LiteralTextLayout.glyphIndex(style.font, text, line.start, Math.min(line.end, to));
            }
        }
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        if (layoutMetricsChanged()) rewrap();
        if (wrappedLines.size == 0) {
            return;
        }
        float callerColor = batch.getPackedColor();
        BitmapFont font = style.font;
        Color fontColor = font.getColor();
        float r = fontColor.r, g = fontColor.g, b = fontColor.b, a = fontColor.a;
        float scaleX = font.getData().scaleX, scaleY = font.getData().scaleY;
        boolean markup = font.getData().markupEnabled;
        try {
            applyTint(batch, parentAlpha);
            if (style.background != null) style.background.draw(batch, getX(), getY(), getWidth(), getHeight());
            textTint.set(style.textColor).mul(drawTint);
            highlightTint.set(style.highlightColor).mul(drawTint);
            float lineHeight = style.font.getLineHeight() + style.lineSpacing;
            float baseline = getY() + getHeight() - style.verticalPadding + style.textBaselineOffset;
            BitmapFontCache cache = style.font.getCache();
            for (int i = 0; i < wrappedLines.size; i++) {
                HintLine line = wrappedLines.get(i);
                cache.setText(line.layout, getX() + style.horizontalPadding, baseline - i * lineHeight);
                cache.setColors(textTint);
                if (line.highlightTo > line.highlightFrom) cache.setColors(highlightTint, line.highlightFrom, line.highlightTo);
                cache.draw(batch);
            }
        } finally {
            batch.setPackedColor(callerColor);
            font.setColor(r, g, b, a);
            font.getData().markupEnabled = markup;
            if (font.getData().scaleX != scaleX || font.getData().scaleY != scaleY) font.getData().setScale(scaleX, scaleY);
        }
    }

    private static final class HintLine {
        final int start, end;
        final GlyphLayout layout = new GlyphLayout();
        int highlightFrom, highlightTo;
        HintLine(int start, int end) { this.start = start; this.end = end; }
    }
}
