package org.sqlcj.pgparser;

/**
 * Where one statement of a multi-statement SQL text begins and how long it is, as PostgreSQL's
 * scanner found it.
 *
 * <p>Both numbers are byte counts in the SQL as UTF-8, so the statement itself is
 * {@code sql.getBytes(UTF_8)} from {@code location}, {@code length} bytes long. They are
 * PostgreSQL's own {@code stmt_location} and {@code stmt_len}, so the trailing semicolon and the
 * whitespace around a statement belong to neither statement.
 *
 * @param location the first byte of the statement
 * @param length the number of bytes the statement is long
 */
public record StatementLocation(int location, int length) {
}
