package org.sqlcj.pgparser.internal;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sqlcj.pgparser.PgParser;
import org.sqlcj.pgparser.PgParserException;
import org.sqlcj.pgparser.nodes.A_Const;
import org.sqlcj.pgparser.nodes.A_Expr;
import org.sqlcj.pgparser.nodes.IntegerValue;
import org.sqlcj.pgparser.nodes.Node;
import org.sqlcj.pgparser.nodes.ParseResult;
import org.sqlcj.pgparser.nodes.ResTarget;
import org.sqlcj.pgparser.nodes.SelectStmt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The deepest inputs, read against the native answers recorded in {@code depth-answers.tsv}.
 *
 * <p>Surefire sets no {@code -Xss}: the library's own thread carries
 * {@link PgQuery#THREAD_STACK_BYTES}, and every input below has to reach one of libpg_query's own
 * limits rather than exhaust the JVM's stack. A trap would fail these tests, because the exception
 * would leave {@link PgQuery}.
 */
class DepthTest {

    /**
     * Where the module's answer differs from the native one, with the module's answer.
     *
     * <p>Both are libpg_query's own errors, and both reject the same input; they differ in which of
     * libpg_query's two depth limits answers first. The protobuf writer walks the tree recursively
     * and calls {@code check_stack_depth}, whose budget is 2,048 kB of C stack on both sides. The
     * protobuf encoder of upb rejects a tree nested deeper than 10,000. On {@code wasm32} only the
     * locals whose address is taken live on the module's own stack, so the writer spends about a
     * fifth as many stack bytes per tree level as the 64-bit native build does. It therefore
     * reaches the limit of the encoder of upb on trees where the native build has already spent
     * its 2,048 kB. The module's turn-over is between 50,000 and 100,000 terms, the native one
     * between 10,000 and 15,000.
     *
     * <p>The module is the more permissive side, so it never rejects an input the native library
     * reads. Narrowing it would need the module's stack sized away from the 8 MiB this build
     * links.
     */
    private static final Map<String, String> MODULE_ANSWERS_THAT_DIFFER = Map.of(
        "chain:15000",
        "error at 0: parse tree is nested too deeply to serialize to protobuf",
        "chain:20000",
        "error at 0: parse tree is nested too deeply to serialize to protobuf",
        "chain:50000",
        "error at 0: parse tree is nested too deeply to serialize to protobuf"
    );

    private static Map<String, String> recorded;

    private static PgQuery pgQuery;

    @BeforeAll
    static void start() {
        recorded = RecordedAnswers.read(RecordedAnswers.DEPTH);
        pgQuery = new PgQuery();
    }

    @AfterAll
    static void stop() {
        pgQuery.close();
    }

    @Test
    void readsLeftDeepChainsAsNativeLibpgQueryDoes() {
        for (int terms : ReferenceInputs.CHAIN_TERMS) {
            check(RecordedAnswers.depthKey("chain", terms), ReferenceInputs.chain(terms));
        }
    }

    @Test
    void readsNestedParenthesesAsNativeLibpgQueryDoes() {
        check(
            RecordedAnswers.depthKey("parentheses", ReferenceInputs.PARENTHESES_DEPTH),
            ReferenceInputs.parentheses()
        );
    }

    /**
     * The deepest input the module still serializes, read through the public API from a thread with
     * a 256 KiB stack.
     *
     * <p>Reading the bytes into the tree recurses once per level, so this is where the decision
     * that decoding runs on the parser thread is proved: on the calling thread's stack the same
     * tree would not fit.
     */
    @Test
    void readsTheDeepestTreeItSerializesFromACallerWithAlmostNoStack() {
        int terms = deepestChainItReads();
        String sql = ReferenceInputs.chain(terms);

        try (PgParser parser = new PgParser()) {
            ParseResult result = onA256KibStack(() -> parser.parse(sql));

            assertEquals(1, result.stmts().size());

            SelectStmt select = (SelectStmt) result.stmts().get(0).stmt();
            Node value = ((ResTarget) select.targetList().get(0)).val();
            int read = 1;

            // The chain is left-deep, so one A_Expr per term after the first.
            while (value instanceof A_Expr expression) {
                read++;
                value = expression.lexpr();
            }

            assertEquals(terms, read, "the tree is not as deep as the SQL");
            assertEquals(new IntegerValue(1), ((A_Const) value).val());
        }
    }

    /** What the module rejects, the public API rejects with PostgreSQL's own message. */
    @Test
    void rejectsThroughThePublicApiWhatTheModuleRejects() {
        try (PgParser parser = new PgParser()) {
            inputs().forEach((key, sql) -> {
                String expected = expected(key);

                if (expected.startsWith("ok ")) {
                    return;
                }

                PgParserException failure = assertThrows(
                    PgParserException.class,
                    () -> parser.parse(sql),
                    key
                );

                assertEquals(
                    expected,
                    Answer.failure(failure.getMessage(), failure.cursorPosition()).describe(),
                    key
                );
            });
        }
    }

    private void check(String key, String sql) {
        String nativeAnswer = recorded.get(key);

        assertNotNull(nativeAnswer, "no native answer recorded for " + key);

        Answer answer = Answer.from(() -> pgQuery.parseProtobuf(sql));
        String expected = MODULE_ANSWERS_THAT_DIFFER.getOrDefault(key, nativeAnswer);

        assertEquals(expected, answer.describe(), key);

        // Whichever answer the module gives, it has to read exactly what the native
        // library reads
        // and reject exactly what it rejects.
        assertEquals(
            nativeAnswer.startsWith("ok "),
            answer.ok(),
            key + ": the module and the native library disagree about reading the input at all"
        );
    }

    /** Every recorded input, by the key its answer is recorded under. */
    private static Map<String, String> inputs() {
        Map<String, String> inputs = new LinkedHashMap<>();

        for (int terms : ReferenceInputs.CHAIN_TERMS) {
            inputs.put(RecordedAnswers.depthKey("chain", terms), ReferenceInputs.chain(terms));
        }

        inputs.put(
            RecordedAnswers.depthKey("parentheses", ReferenceInputs.PARENTHESES_DEPTH),
            ReferenceInputs.parentheses()
        );

        return inputs;
    }

    /** The answer this build has to give, which is the native one unless it is listed above. */
    private static String expected(String key) {
        String nativeAnswer = recorded.get(key);

        assertNotNull(nativeAnswer, "no native answer recorded for " + key);

        return MODULE_ANSWERS_THAT_DIFFER.getOrDefault(key, nativeAnswer);
    }

    private static int deepestChainItReads() {
        int deepest = 0;

        for (int terms : ReferenceInputs.CHAIN_TERMS) {
            if (expected(RecordedAnswers.depthKey("chain", terms)).startsWith("ok ")) {
                deepest = Math.max(deepest, terms);
            }
        }

        assertTrue(deepest > 0, "no chain is read at all");

        return deepest;
    }

    /**
     * Runs one call on a thread with a 256 KiB stack, which is a quarter of what a JVM gives a
     * thread by default and far too little to walk a tree this deep.
     */
    private static <T> T onA256KibStack(Supplier<T> work) {
        List<T> answer = new ArrayList<>();
        List<Throwable> failed = new ArrayList<>();
        Thread caller = new Thread(null, () -> {
            try {
                answer.add(work.get());
            } catch (Throwable thrown) {
                failed.add(thrown);
            }
        }, "small-stack-caller", 256 * 1024);

        caller.start();

        try {
            caller.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();

            throw new IllegalStateException(e);
        }

        if (!failed.isEmpty()) {
            throw new IllegalStateException("the call failed on a 256 KiB stack", failed.get(0));
        }

        return answer.get(0);
    }
}
