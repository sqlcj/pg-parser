package org.sqlcj.pgparser;

import java.io.Serial;

/**
 * SQL that PostgreSQL rejected, with PostgreSQL's own message and cursor position, neither of them
 * changed or added to.
 *
 * <p>{@link #getMessage()} is the message PostgreSQL would have logged, such as
 * {@code syntax error at or near "FROM"}.
 */
public final class PgParserException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * PostgreSQL's own cursor position, which this exception carries as it was given.
     *
     * @serial
     */
    private final int cursorPosition;

    PgParserException(String message, int cursorPosition) {
        super(message);
        this.cursorPosition = cursorPosition;
    }

    /**
     * PostgreSQL's {@code cursorpos}: where in the SQL it stopped, counted in characters from 1,
     * or 0 where PostgreSQL reported no position.
     *
     * <p>This is the one position in this library that is not a byte offset. PostgreSQL counts the
     * characters of the text it was given, so a multibyte character before the error counts once:
     * for {@code SELECT 'ä', FROM x} the position is 13, which is the thirteenth character, while
     * the byte offset of {@code FROM} is 13 as well and its one-based byte count is 14. A location
     * in a parse tree, in a token, or in a {@link StatementLocation} is a byte offset.
     *
     * <p>A character is a Unicode code point, which is what PostgreSQL counts. A Java
     * {@code String} counts a code point above {@code U+FFFF} as two {@code char}s, so
     * {@link String#codePointCount(int, int)} rather than {@link String#length()} compares with
     * this position.
     *
     * @return PostgreSQL's cursor position, as it was given
     */
    public int cursorPosition() {
        return cursorPosition;
    }
}
