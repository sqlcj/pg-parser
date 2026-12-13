package org.sqlcj.pgparser;

import org.sqlcj.pgparser.internal.PgQuery;
import org.sqlcj.pgparser.internal.PgQueryFailure;
import org.sqlcj.pgparser.nodes.ParseResult;
import org.sqlcj.pgparser.nodes.ScanResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * PostgreSQL's own SQL parser: it reads SQL with PostgreSQL 18's grammar and answers with
 * PostgreSQL's own parse tree, statement boundaries, or tokens.
 *
 * <p>One object owns one instance of the parser and the thread it runs on, so it is built once and
 * used for as long as SQL has to be read:
 *
 * <pre>
 * try (PgParser parser = new PgParser()) {
 *     ParseResult result = parser.parse("SELECT id FROM users WHERE id = $1");
 * }
 * </pre>
 *
 * <p><b>Positions.</b> Every location in a parse tree, and every {@code start} and {@code end} of a
 * scanned token, is a byte offset into the SQL as UTF-8, which is how PostgreSQL counts; so is a
 * {@link StatementLocation}. {@link PgParserException#cursorPosition()} is PostgreSQL's
 * {@code cursorpos} instead, which counts characters, that is code points, from 1.
 *
 * <p><b>Threads.</b> An object is safe to use from several threads, which take turns, because the
 * parser is single-threaded; a program that reads SQL on several threads at once gives each of them
 * its own object. The calling thread needs no stack of its own: reading and decoding both happen on
 * the parser's thread, which is created with the stack PostgreSQL's grammar and libpg_query's own
 * depth limits need.
 *
 * <p><b>Closing.</b> {@link #close()} stops that thread and releases the parser's memory. There is
 * no shared instance to close, and nothing here keeps static state, so a class loader that is done
 * with this library can be collected. {@link #parse(String)}, {@link #split(String)}, and
 * {@link #scan(String)} throw {@link IllegalStateException} after {@code close()}, and so does a
 * call whose own thread is interrupted while the parser is working; the interrupt is restored
 * before the exception leaves.
 */
public final class PgParser implements AutoCloseable {

    private final PgQuery pgQuery = new PgQuery();

    /** A parser, with the thread it runs on. */
    public PgParser() {
    }

    /**
     * PostgreSQL's parse tree for {@code sql}, which may hold several statements.
     *
     * @param sql the SQL to read, taken as UTF-8
     * @return the {@code ParseResult} PostgreSQL's parser produced
     * @throws PgParserException if PostgreSQL rejects the SQL
     * @throws IllegalStateException if this parser is closed, or if the calling thread is
     *     interrupted while the parser is working
     */
    public ParseResult parse(String sql) {
        return answer(() -> pgQuery.parseResult(utf8(sql)));
    }

    /**
     * Where each statement in {@code sql} starts and how long it is, found by PostgreSQL's scanner
     * alone, so that a statement that the parser rejects is still located.
     *
     * @param sql the SQL to split, taken as UTF-8
     * @return one {@link StatementLocation} per statement, in the order they were written
     * @throws PgParserException if PostgreSQL's scanner rejects the SQL
     * @throws IllegalStateException if this parser is closed, or if the calling thread is
     *     interrupted while the parser is working
     */
    public List<StatementLocation> split(String sql) {
        int[] locations = answer(() -> pgQuery.splitWithScanner(utf8(sql)));
        List<StatementLocation> statements = new ArrayList<>(locations.length / 2);

        for (int i = 0; i < locations.length; i += 2) {
            statements.add(new StatementLocation(locations[i], locations[i + 1]));
        }

        return Collections.unmodifiableList(statements);
    }

    /**
     * The tokens PostgreSQL's scanner read {@code sql} as, keywords among them.
     *
     * @param sql the SQL to scan, taken as UTF-8
     * @return the {@code ScanResult} PostgreSQL's scanner produced
     * @throws PgParserException if PostgreSQL's scanner rejects the SQL
     * @throws IllegalStateException if this parser is closed, or if the calling thread is
     *     interrupted while the parser is working
     */
    public ScanResult scan(String sql) {
        return answer(() -> pgQuery.scanResult(utf8(sql)));
    }

    /** Stops the parser's thread. A call after this fails. */
    @Override
    public void close() {
        pgQuery.close();
    }

    /** PostgreSQL's own failure, which leaves this library as a {@link PgParserException}. */
    private static <T> T answer(Answer<T> answer) {
        try {
            return answer.get();
        } catch (PgQueryFailure failure) {
            throw new PgParserException(failure.message(), failure.cursorPosition());
        }
    }

    private static byte[] utf8(String sql) {
        return sql.getBytes(StandardCharsets.UTF_8);
    }

    /** One call into the parser, so that a failure is turned over in one place. */
    private interface Answer<T> {

        T get();
    }
}
