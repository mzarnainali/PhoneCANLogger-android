package com.example.phonecanlogger;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Joins the pieces of a diagnostic message (ISO-TP, ISO 15765-2) back together.
 *
 * A CAN frame holds only 8 bytes, so a longer message such as a Mode 22 answer is split up:
 *
 *   first byte 0x0L          Single frame:      L bytes of data follow (a short message)
 *   first byte 0x1H 0xLL     First frame:       HLL = total message length, then the first 6 bytes
 *   first byte 0x2N          Consecutive frame: N = counter 1,2,3...F,0,1..., then up to 7 bytes
 *   first byte 0x3.          Flow control:      the tester saying "go ahead"; carries no data
 *
 * Example (your Honda): 10 39 62 26 10 FF FD FF   = a 0x39 = 57 byte message starts
 *                       21 .. .. .. .. .. .. ..   = bytes 7 to 13 ... up to 28 = last bytes
 *
 * Only frames from diagnostic IDs are treated this way (see isDiagnosticId),
 * so ordinary broadcast frames are never touched.
 */
public class IsoTpReassembler {

    private static final int SINGLE_FRAME = 0;
    private static final int FIRST_FRAME = 1;
    private static final int CONSECUTIVE_FRAME = 2;
    private static final int FLOW_CONTROL = 3;

    /** A message that is still arriving. */
    private static class Assembly {
        final int[] payload;        // the finished message will be here
        int bytesReceived = 0;
        int nextCounter = 1;        // the counter the next consecutive frame must carry

        Assembly(int totalLength) {
            payload = new int[totalLength];
        }
    }

    // One unfinished message per bus + CAN ID.
    private final Map<String, Assembly> inProgress = new HashMap<>();

    private int abortedMessages = 0;   // messages dropped because a frame was missing

    /** Diagnostic IDs: 29-bit 0x18DAxxxx (physical) and 0x18DBxxxx (functional), 11-bit 0x7DF and 0x7E0-0x7EF. */
    public static boolean isDiagnosticId(long id, boolean extended) {
        if (extended) {
            long top = id >> 16;
            return top == 0x18DA || top == 0x18DB;
        }
        return id == 0x7DF || (id >= 0x7E0 && id <= 0x7EF);
    }

    /** True if this frame should go through process() instead of being shown as it is. */
    public boolean handles(FrameRow frame) {
        if (frame.length < 1 || !isDiagnosticId(frame.id, frame.extended)) return false;
        return (frame.data[0] >> 4) <= FLOW_CONTROL;
    }

    /**
     * Feed one frame (only frames where handles() is true).
     * Returns the finished message, or null if there is nothing to show yet
     * (more frames are needed, or it was a flow control frame).
     */
    public FrameRow process(FrameRow frame) {
        switch (frame.data[0] >> 4) {
            case SINGLE_FRAME:
                return readSingleFrame(frame);
            case FIRST_FRAME:
                readFirstFrame(frame);
                return null;
            case CONSECUTIVE_FRAME:
                return readConsecutiveFrame(frame);
            default:
                return null;   // flow control
        }
    }

    public void clear() {
        inProgress.clear();
    }

    /** How many messages were thrown away because a frame was missing or out of order. */
    public int getAbortedMessages() {
        return abortedMessages;
    }

    // ------------------------------------------------------------------

    private FrameRow readSingleFrame(FrameRow frame) {
        int length = frame.data[0] & 0x0F;
        if (length == 0 || length > frame.length - 1) return null;   // not a valid short message

        inProgress.remove(frame.key());
        int[] payload = Arrays.copyOfRange(frame.data, 1, 1 + length);
        return FrameRow.message(frame, payload);
    }

    private void readFirstFrame(FrameRow frame) {
        if (frame.length < 3) return;
        int totalLength = ((frame.data[0] & 0x0F) << 8) | frame.data[1];
        if (totalLength < 8) return;   // a first frame is only used for messages longer than 7 bytes

        if (inProgress.remove(frame.key()) != null) abortedMessages++;   // the old one never finished

        Assembly assembly = new Assembly(totalLength);
        int count = Math.min(totalLength, frame.length - 2);
        System.arraycopy(frame.data, 2, assembly.payload, 0, count);
        assembly.bytesReceived = count;
        inProgress.put(frame.key(), assembly);
    }

    private FrameRow readConsecutiveFrame(FrameRow frame) {
        Assembly assembly = inProgress.get(frame.key());
        if (assembly == null) return null;   // the start of this message was never seen

        int counter = frame.data[0] & 0x0F;
        if (counter != assembly.nextCounter) {
            inProgress.remove(frame.key());  // a frame was lost: this message can't be trusted
            abortedMessages++;
            return null;
        }

        int count = Math.min(assembly.payload.length - assembly.bytesReceived, frame.length - 1);
        System.arraycopy(frame.data, 1, assembly.payload, assembly.bytesReceived, count);
        assembly.bytesReceived += count;
        assembly.nextCounter = (counter + 1) & 0x0F;

        if (assembly.bytesReceived < assembly.payload.length) return null;   // still more to come

        inProgress.remove(frame.key());
        return FrameRow.message(frame, assembly.payload);
    }
}
