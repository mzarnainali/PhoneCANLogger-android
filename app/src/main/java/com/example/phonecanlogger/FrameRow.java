package com.example.phonecanlogger;

import java.util.Arrays;
import java.util.Locale;

/**
 * One line in the frame list. It is either a single CAN frame, or (in overwrite mode)
 * a whole diagnostic message that IsoTpReassembler joined together from several frames.
 */
public class FrameRow {

    /** How a bit (or byte) should be coloured. */
    public static final int STATE_NEVER = 0;    // has never changed: no colour
    public static final int STATE_OLD = 1;      // changed before, but not in the last 5 seconds: blue
    public static final int STATE_RECENT = 2;   // changed in the last 5 seconds: red

    public static final long RECENT_MS = 5000;  // how long a change stays red
    public static final long NEVER = -1;        // "this bit has never changed"

    public static final int BYTES_PER_LINE = 8; // long messages are shown 8 bytes per line

    public final long timestamp;   // microseconds, as sent by the board
    public final long id;
    public final boolean extended;
    public final int bus;
    public final int length;
    public final int[] data;
    public int count = 1;          // only used in overwrite mode: how many times this line was updated

    /**
     * For every bit: the time (SystemClock.elapsedRealtime) it last changed, or NEVER.
     * Index = byteNumber * 8 + bitNumber, where bit 0 is the least significant bit.
     * Filled in by ChangeTracker. It is a snapshot taken when this row arrived.
     */
    public long[] bitChangeMs;

    /**
     * Rows with the same key replace each other in overwrite mode, and the keys are sorted
     * to decide the order of the lines. See rawKey() and messageKey().
     */
    private final String key;

    /**
     * A single CAN frame. Its key gives one line per bus + ID, sorted by ID.
     * The leading "0" puts normal frames above diagnostic messages (which start with "1").
     */
    private FrameRow(CanFrame f) {
        timestamp = f.timestamp;
        id = f.id;
        extended = f.extended;
        bus = f.bus;
        length = f.length;
        data = Arrays.copyOf(f.data, f.length);
        key = "0" + hex(bus, 2) + hex(id, 8);
    }

    /** A whole message, finished by lastFrame. */
    private FrameRow(FrameRow lastFrame, int[] payload) {
        timestamp = lastFrame.timestamp;
        id = lastFrame.id;
        extended = lastFrame.extended;
        bus = lastFrame.bus;
        length = payload.length;
        data = payload;
        key = messageKey(bus, id, extended, payload);
    }

    public static FrameRow from(CanFrame frame) {
        return new FrameRow(frame);
    }

    public static FrameRow message(FrameRow lastFrame, int[] payload) {
        return new FrameRow(lastFrame, payload);
    }

    public String key() {
        return key;
    }

    // ---------------- keys ----------------

    /** Upper-case hex with leading zeros, e.g. hex(0x1A0, 8) = "000001A0". */
    private static String hex(long value, int digits) {
        StringBuilder sb = new StringBuilder(Long.toHexString(value).toUpperCase(Locale.US));
        while (sb.length() < digits) sb.insert(0, '0');
        return sb.toString();
    }

    /**
     * Diagnostic messages: one line per (ECU, service, PID, request/response).
     * Sorted so a request and its response end up right under each other:
     *
     *    18DA11F1   22 26 10            (request)
     *    18DAF111   62 26 10 FF FD ...  (response)
     */
    private static String messageKey(int bus, long id, boolean extended, int[] payload) {
        int service = payload.length > 0 ? payload[0] : 0;
        boolean isNegativeResponse = (service == 0x7F);
        boolean isResponse = (service & 0x40) != 0;   // 0x62, 0x41, 0x7F ...

        // The service this message belongs to (a 0x62 response belongs to service 0x22).
        int requestService = service;
        if (isNegativeResponse && payload.length > 1) {
            requestService = payload[1];
        } else if (isResponse) {
            requestService = service - 0x40;
        }

        // Which PID it is: 2 bytes for "read data by identifier" (0x22), otherwise 1 byte.
        // For a negative response (7F, service, error code) the error code takes that place.
        long detail = 0;
        if (isNegativeResponse) {
            detail = payload.length > 2 ? payload[2] : 0;
        } else {
            int pidBytes = (requestService == 0x22) ? 2 : 1;
            for (int i = 1; i <= pidBytes && i < payload.length; i++) {
                detail = (detail << 8) | payload[i];
            }
        }

        // The ECU's own address: the target of a request, the sender of a response.
        int ecu;
        if (extended) {
            ecu = (int) (isResponse ? (id & 0xFF) : ((id >> 8) & 0xFF));
        } else {
            ecu = (int) (id & 0x7);   // 0x7E0..0x7E7 requests and 0x7E8..0x7EF responses
        }

        return "1" + hex(bus, 2) + hex(ecu, 2) + hex(requestService, 2) + hex(detail, 4)
                + (isResponse ? "1" : "0") + hex(id, 8);
    }

    // ---------------- colouring ----------------

    public int bitState(int byteIndex, int bitNumber, long nowMs) {
        if (bitChangeMs == null) return STATE_NEVER;
        long changedAt = bitChangeMs[byteIndex * 8 + bitNumber];
        if (changedAt == NEVER) return STATE_NEVER;
        return (nowMs - changedAt < RECENT_MS) ? STATE_RECENT : STATE_OLD;
    }

    /** A whole byte gets the "hottest" colour of its 8 bits. */
    public int byteState(int byteIndex, long nowMs) {
        int result = STATE_NEVER;
        for (int bit = 0; bit < 8; bit++) {
            result = Math.max(result, bitState(byteIndex, bit, nowMs));
        }
        return result;
    }

    // ---------------- text ----------------

    /** Standard IDs show 3 hex digits, extended IDs show 8. */
    public String idText() {
        return String.format(Locale.US, extended ? "%08X" : "%03X", id);
    }

    public String byteText(int index) {
        return String.format(Locale.US, "%02X", data[index]);
    }

    /** Time, ID, bus and length. Same column widths as headerPrefix(), so they line up. */
    public String prefixText() {
        return String.format(Locale.US, "%9.3f %-8s %2d %3d  ",
                timestamp / 1000000.0, idText(), bus, length);
    }

    /** Column titles for the part of the line that prefixText() fills in. */
    public static String headerPrefix() {
        return String.format(Locale.US, "%9s %-8s %2s %3s  ", "Time(s)", "ID", "Bs", "Ln");
    }

    /**
     * Start of the 2nd, 3rd ... line of a long message. The columns stay empty
     * except "Ln", which shows which byte the line starts at (+8, +16, ...).
     */
    public static String continuationPrefix(int firstByteOnLine) {
        return String.format(Locale.US, "%9s %-8s %2s %3s  ", "", "", "", "+" + firstByteOnLine);
    }

    public String dataText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(byteText(i));
        }
        return sb.toString();
    }

    /** Plain text version of the whole line (no colours, no line breaks). */
    public String toLine(boolean showCount) {
        String line = prefixText() + dataText();
        if (showCount) line += "  x" + count;
        return line;
    }
}
