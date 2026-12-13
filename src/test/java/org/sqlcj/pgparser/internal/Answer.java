package org.sqlcj.pgparser.internal;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * One answer, from the module or from the native reference, in the form both sides share: the
 * bytes libpg_query produced, or the message and cursor position it reported.
 *
 * <p>The data is libpg_query's own answer, held as it is rather than copied, because an answer is
 * as large as the parse tree it carries. Two answers are compared with {@link #differsFrom(Answer)},
 * which compares the bytes themselves, never with {@code equals}.
 */
@SuppressWarnings("ArrayRecordComponent")
record Answer(byte[] data, String message, int cursorPosition) {

    static Answer of(byte[] data) {
        return new Answer(data, null, 0);
    }

    static Answer failure(String message, int cursorPosition) {
        return new Answer(null, message, cursorPosition);
    }

    /** The module's answer for one call, with a failure read back off the exception. */
    static Answer from(ModuleCall call) {
        try {
            return of(call.answer());
        } catch (PgQueryFailure failure) {
            return failure(failure.getMessage(), failure.cursorPosition());
        }
    }

    boolean ok() {
        return data != null;
    }

    /** Whether this answer is not the one {@code other} holds, which is what every caller asks. */
    boolean differsFrom(Answer other) {
        if (ok() != other.ok()) {
            return true;
        }

        return ok()
            ? !Arrays.equals(data, other.data)
            : cursorPosition != other.cursorPosition || !message.equals(other.message);
    }

    String sha256() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A short form for an assertion message, and the form the recorded answers hold. */
    String describe() {
        return ok()
            ? "ok " + data.length + " bytes sha256 " + sha256()
            : "error at " + cursorPosition + ": " + message;
    }

    /** One call into the module, so that a failure is caught in one place. */
    interface ModuleCall {

        byte[] answer();
    }
}
