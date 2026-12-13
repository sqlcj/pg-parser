package org.sqlcj.pgparser.internal;

import java.io.Serial;
import java.util.Objects;

/**
 * A failure libpg_query reported, carrying PostgreSQL's own message and cursor position exactly as
 * they were given.
 */
public final class PgQueryFailure extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final int cursorPosition;

    PgQueryFailure(String message, int cursorPosition) {
        super(message);
        this.cursorPosition = cursorPosition;
    }

    /**
     * PostgreSQL's own message, which the only constructor always carries;
     * {@link #getMessage()} answers with the same text, as nullably as a {@code Throwable} declares
     * it.
     */
    public String message() {
        return Objects.requireNonNull(getMessage());
    }

    /** PostgreSQL's {@code cursorpos}, as it was given. */
    public int cursorPosition() {
        return cursorPosition;
    }
}
