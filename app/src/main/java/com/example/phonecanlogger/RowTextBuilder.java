package com.example.phonecanlogger;

import android.graphics.Color;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;

/**
 * Builds the coloured text for the frame list.
 *
 * Two kinds of colour are used:
 *  - Byte position: bytes 0-1 have a light grey background, bytes 2-3 have none,
 *    bytes 4-5 have grey again, and so on. So "grey, grey, plain, plain, grey, grey..."
 *    tells you the byte number without counting.
 *  - Changes: a changed bit/byte turns red (last 5 seconds) or blue (changed earlier).
 *    This colour replaces the grey on that byte.
 */
public class RowTextBuilder {

    private static final int RED = Color.rgb(229, 57, 53);          // changed in the last 5 seconds
    private static final int BLUE = Color.rgb(30, 136, 229);        // changed earlier, quiet since
    private static final int SHADE = Color.rgb(222, 228, 238);      // light grey-blue for bytes 0-1, 4-5, ...

    /** Column titles. They are built with the same widths as the rows so everything lines up. */
    public static CharSequence header(boolean binary) {
        SpannableStringBuilder text = new SpannableStringBuilder(FrameRow.headerPrefix());
        if (binary) {
            text.append("bits (B0-3, B4-7 ...)");
        } else {
            for (int i = 0; i < 8; i++) {
                appendSeparator(text, i);
                appendCell(text, "B" + i, isShadedByte(i), FrameRow.STATE_NEVER);
            }
        }
        return text;
    }

    /**
     * binary = false: data as hex bytes, a byte is coloured if any of its bits changed.
     * binary = true:  data as 0/1 bits (4 bytes per line), every bit coloured on its own.
     */
    public static CharSequence build(FrameRow row, boolean binary, boolean showCount, long nowMs) {
        SpannableStringBuilder text = new SpannableStringBuilder(row.prefixText());

        if (binary) {
            if (showCount) text.append("x").append(String.valueOf(row.count));
            for (int i = 0; i < row.length; i++) {
                if (i % 4 == 0) {
                    // New line, labelled with the byte numbers it holds, e.g. "B4-7".
                    int last = Math.min(i + 3, row.length - 1);
                    text.append("\n").append(String.format("%-7s", "B" + i + "-" + last));
                } else {
                    appendSeparator(text, i);
                }
                for (int bit = 7; bit >= 0; bit--) {   // most significant bit first
                    String digit = ((row.data[i] >> bit) & 1) == 1 ? "1" : "0";
                    appendCell(text, digit, isShadedByte(i), row.bitState(i, bit, nowMs));
                }
            }
        } else {
            // 8 bytes per line, so long messages line up under the B0..B7 column titles.
            // The count (x5) goes at the end of the first line.
            int firstLineEnd = Math.min(row.length, FrameRow.BYTES_PER_LINE);
            for (int i = 0; i < row.length; i++) {
                if (i > 0 && i % FrameRow.BYTES_PER_LINE == 0) {
                    text.append("\n").append(FrameRow.continuationPrefix(i));
                } else {
                    appendSeparator(text, i);
                }
                appendCell(text, row.byteText(i), isShadedByte(i), row.byteState(i, nowMs));
                if (showCount && i == firstLineEnd - 1) text.append("  x").append(String.valueOf(row.count));
            }
            if (showCount && row.length == 0) text.append("x").append(String.valueOf(row.count));
        }
        return text;
    }

    /** The colour key shown above the list. */
    public static CharSequence legend() {
        SpannableStringBuilder text = new SpannableStringBuilder();
        appendCell(text, " changed < 5 s ago ", false, FrameRow.STATE_RECENT);
        text.append("  ");
        appendCell(text, " changed earlier ", false, FrameRow.STATE_OLD);
        text.append("  never changed");
        return text;
    }

    // ------------------------------------------------------------------

    /** Bytes 0,1 / 4,5 / 8,9 ... get the grey background. Bytes 2,3 / 6,7 ... stay plain. */
    private static boolean isShadedByte(int byteIndex) {
        return (byteIndex / 2) % 2 == 0;
    }

    /**
     * The space before byte number i (nothing before byte 0).
     * Inside a grey pair the space is grey too, so the pair looks like one block.
     */
    private static void appendSeparator(SpannableStringBuilder text, int byteIndex) {
        if (byteIndex == 0) return;
        boolean insideGreyPair = (byteIndex % 2 == 1) && isShadedByte(byteIndex);
        appendCell(text, " ", insideGreyPair, FrameRow.STATE_NEVER);
    }

    /** Adds a piece of text. A change colour wins over the grey byte-position shade. */
    private static void appendCell(SpannableStringBuilder text, String piece, boolean shaded, int state) {
        int start = text.length();
        text.append(piece);

        int background = 0;
        if (state == FrameRow.STATE_RECENT) {
            background = RED;
        } else if (state == FrameRow.STATE_OLD) {
            background = BLUE;
        } else if (shaded) {
            background = SHADE;
        } else {
            return; // plain text, no spans needed
        }

        text.setSpan(new BackgroundColorSpan(background), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (state != FrameRow.STATE_NEVER) {
            text.setSpan(new ForegroundColorSpan(Color.WHITE), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
}
