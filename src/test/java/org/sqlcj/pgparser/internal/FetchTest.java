package org.sqlcj.pgparser.internal;

import org.junit.jupiter.api.Test;
import org.sqlcj.pgparser.nodes.FetchStmt;
import org.sqlcj.pgparser.nodes.ParseResult;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@code FETCH ALL}, {@code MOVE ALL}, and the largest count a {@code FETCH} can name, read against
 * the native bytes recorded in {@code fetch-answers.tsv}.
 *
 * <p>{@code FetchStmt.howMany} is the only C {@code long} libpg_query writes, and {@code FETCH_ALL}
 * is its maximum. A C {@code long} is 32 bits wide on {@code wasm32}, so without the build's WASI
 * change {@code ALL} would carry 2,147,483,647, which is also what {@code FETCH 2147483647} asks
 * for, and nothing after the module could tell the two apart.
 *
 * <p>It is also the one field that shows a 64-bit value surviving the whole way: the module writes
 * it as a protobuf {@code int64}, the generated reader reads it as a Java {@code long}, and the
 * generated writer writes the same bytes back.
 */
class FetchTest {

    /** What each recorded statement asks for, {@code ALL} being the largest a C {@code long} holds. */
    private static final Map<String, Long> HOW_MANY = Map.of(
        "FETCH ALL FROM c",
        Long.MAX_VALUE,
        "fetch backward all in c1",
        Long.MAX_VALUE,
        "MOVE FORWARD ALL FROM c",
        Long.MAX_VALUE,
        "MOVE BACKWARD ALL IN xc",
        Long.MAX_VALUE,
        "FETCH 2147483647 FROM c",
        2147483647L
    );

    @Test
    void readsEveryFetchCountAsNativeLibpgQueryDoes() {
        Map<String, String> recorded = RecordedAnswers.read(RecordedAnswers.FETCH);

        try (PgQuery pgQuery = new PgQuery()) {
            for (String sql : ReferenceInputs.FETCH_STATEMENTS) {
                String expected = recorded.get(sql);

                assertNotNull(expected, "no native answer recorded for " + sql);
                assertEquals(expected, HexFormat.of().formatHex(pgQuery.parseProtobuf(sql)), sql);
            }
        }
    }

    @Test
    void readsEveryFetchCountIntoTheTree() {
        try (PgQuery pgQuery = new PgQuery()) {
            for (String sql : ReferenceInputs.FETCH_STATEMENTS) {
                ParseResult result = pgQuery.parseResult(sql.getBytes(StandardCharsets.UTF_8));

                assertEquals(HOW_MANY.get(sql), howMany(result), sql);
            }
        }
    }

    /** The recorded native bytes, read into the tree and written back byte for byte. */
    @Test
    void writesTheRecordedBytesBackUnchanged() {
        Map<String, String> recorded = RecordedAnswers.read(RecordedAnswers.FETCH);

        for (String sql : ReferenceInputs.FETCH_STATEMENTS) {
            String expected = recorded.get(sql);

            assertNotNull(expected, "no native answer recorded for " + sql);

            byte[] bytes = HexFormat.of().parseHex(expected);
            ParseResult result = ProtobufDecoder.parseResult(bytes);

            assertEquals(HOW_MANY.get(sql), howMany(result), sql);
            assertArrayEquals(bytes, ProtobufEncoder.parseResult(result), sql);
        }
    }

    private static long howMany(ParseResult result) {
        assertEquals(1, result.stmts().size());

        return assertInstanceOf(
            FetchStmt.class,
            result.stmts().get(0).stmt(),
            "not a FetchStmt"
        ).howMany();
    }
}
