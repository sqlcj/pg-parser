package org.sqlcj.pgparser.internal;

import java.util.List;

/**
 * The inputs the recorded native answers were taken for, so that the recorder and the tests that
 * read its files build exactly the same SQL.
 */
final class ReferenceInputs {

    /**
     * Left-deep chains of this many terms. A chain builds one parse node per term, which is what
     * reaches PostgreSQL's own {@code check_stack_depth}; the native library reads the smaller
     * sizes and rejects the larger ones.
     */
    static final int[] CHAIN_TERMS = { 1000, 5000, 10000, 15000, 20000, 50000, 100000 };

    /** Nested parentheses add no parse node and meet bison's own YYMAXDEPTH instead. */
    static final int PARENTHESES_DEPTH = 10000;

    /**
     * Every {@code FetchStmt} count the module has to answer exactly: {@code ALL} in both
     * directions for {@code FETCH} and {@code MOVE}, and the largest count the grammar's own
     * {@code SignedIconst} can carry, which is the value a 32-bit {@code long} would confuse with
     * {@code ALL}.
     */
    static final List<String> FETCH_STATEMENTS = List.of(
        "FETCH ALL FROM c",
        "fetch backward all in c1",
        "MOVE FORWARD ALL FROM c",
        "MOVE BACKWARD ALL IN xc",
        "FETCH 2147483647 FROM c"
    );

    private ReferenceInputs() {
    }

    /** {@code SELECT 1+1+...+1} with {@code terms} terms. */
    static String chain(int terms) {
        return "SELECT 1" + "+1".repeat(terms - 1);
    }

    /** {@code SELECT ((...1...))} nested {@link #PARENTHESES_DEPTH} deep. */
    static String parentheses() {
        return "SELECT " + "(".repeat(PARENTHESES_DEPTH) + "1" + ")".repeat(PARENTHESES_DEPTH);
    }
}
