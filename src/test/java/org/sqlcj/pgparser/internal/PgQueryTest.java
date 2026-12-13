package org.sqlcj.pgparser.internal;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the module answers through the entry point, and what the entry point does around it. */
class PgQueryTest {

    @Test
    void parsesIntoProtobufBytes() {
        try (PgQuery pgQuery = new PgQuery()) {
            assertTrue(pgQuery.parseProtobuf("SELECT 1").length > 0);
        }
    }

    @Test
    void readsBytesThatAreNotUtf8() {
        // collate.windows.win1252.sql in libpg_query's regression SQL is not UTF-8.
        byte[] sql = { 'S', 'E', 'L', 'E', 'C', 'T', ' ', '\'', (byte) 0xe4, '\'' };

        try (PgQuery pgQuery = new PgQuery()) {
            assertTrue(pgQuery.parseProtobuf(sql).length > 0);
        }
    }

    @Test
    void carriesPostgresMessageAndCursorPosition() {
        try (PgQuery pgQuery = new PgQuery()) {
            PgQueryFailure failure = assertThrows(PgQueryFailure.class, () -> pgQuery.parseProtobuf("SELECT FROM"));

            assertEquals("syntax error at end of input", failure.getMessage());
            assertEquals(12, failure.cursorPosition());
        }
    }

    @Test
    void splitsIntoLocationsAndLengths() {
        try (PgQuery pgQuery = new PgQuery()) {
            assertArrayEquals(new int[] { 0, 8, 9, 9 }, pgQuery.splitWithScanner("SELECT 1; SELECT 2"));
        }
    }

    @Test
    void scansIntoProtobufBytes() {
        try (PgQuery pgQuery = new PgQuery()) {
            assertTrue(pgQuery.scan("SELECT 1").length > 0);
        }
    }

    @Test
    void answersAgainAfterAFailure() {
        try (PgQuery pgQuery = new PgQuery()) {
            byte[] before = pgQuery.parseProtobuf("SELECT 1");

            assertThrows(PgQueryFailure.class, () -> pgQuery.parseProtobuf("SELECT FROM"));
            assertArrayEquals(before, pgQuery.parseProtobuf("SELECT 1"));
        }
    }

    /** A trap discards the module instance it happened in, and the next call builds a fresh one. */
    @Test
    void answersAgainAfterATrap() {
        try (PgQuery pgQuery = new PgQuery(256 * 1024)) {
            byte[] expected;

            try (PgQuery roomy = new PgQuery()) {
                expected = roomy.parseProtobuf("SELECT 1");
            }

            assertThrows(
                Throwable.class,
                () -> pgQuery.parseProtobuf(ReferenceInputs.chain(10_000)),
                "a 256 kB thread stack should not reach PostgreSQL's own depth limit"
            );
            assertArrayEquals(expected, pgQuery.parseProtobuf("SELECT 1"));
        }
    }

    @Test
    void closeStopsTheThread() {
        PgQuery pgQuery = new PgQuery();

        pgQuery.parseProtobuf("SELECT 1");
        pgQuery.close();

        assertFalse(threadIsAlive(), "the parser thread is still running");
        assertThrows(IllegalStateException.class, () -> pgQuery.parseProtobuf("SELECT 1"));
    }

    @Test
    void readsEveryEntryPointFromOneInstance() {
        byte[] sql = "SELECT 1; SELECT 2".getBytes(StandardCharsets.UTF_8);

        try (PgQuery pgQuery = new PgQuery()) {
            assertTrue(pgQuery.parseProtobuf(sql).length > 0);
            assertEquals(4, pgQuery.splitWithScanner(sql).length);
            assertTrue(pgQuery.scan(sql).length > 0);
        }
    }

    private static boolean threadIsAlive() {
        return Thread.getAllStackTraces().keySet().stream()
            .anyMatch(thread -> "pg-parser".equals(thread.getName()) && thread.isAlive());
    }
}
