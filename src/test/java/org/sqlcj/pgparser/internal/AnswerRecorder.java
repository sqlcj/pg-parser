package org.sqlcj.pgparser.internal;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Records the native answers the default build's depth and FETCH tests compare against.
 *
 * <p>Run through {@code tools/record-answers.sh}, which builds the native reference first. The
 * files it writes are committed, so no test in the default build needs a C compiler.
 */
final class AnswerRecorder {

    private AnswerRecorder() {
    }

    public static void main(String[] args) {
        if (args.length != 2) {
            throw new IllegalArgumentException(
                "usage: AnswerRecorder <reference program> <resource directory>"
            );
        }

        Path resources = Path.of(args[1]);

        try (NativeReference reference = new NativeReference(Path.of(args[0]))) {
            RecordedAnswers.write(
                resources.resolve(RecordedAnswers.DEPTH),
                """
                    # Native libpg_query 18.1.0's answers for the deepest inputs, recorded once by
                    # AnswerRecorder. The key is the input ReferenceInputs builds, and the value is
                    # Answer.describe(): either the length and SHA-256 of the ParseResult protobuf
                    # message, or PostgreSQL's cursor position and message.
                    """,
                depthAnswers(reference)
            );
            RecordedAnswers.write(
                resources.resolve(RecordedAnswers.FETCH),
                """
                    # Native libpg_query 18.1.0's ParseResult protobuf bytes, as hex, for every
                    # FetchStmt count the module has to answer exactly. Recorded once by
                    # AnswerRecorder.
                    """,
                fetchAnswers(reference)
            );
        }
    }

    private static Map<String, String> depthAnswers(NativeReference reference) {
        Map<String, String> rows = new LinkedHashMap<>();

        for (int terms : ReferenceInputs.CHAIN_TERMS) {
            rows.put(
                RecordedAnswers.depthKey("chain", terms),
                answer(reference, ReferenceInputs.chain(terms))
            );
        }

        rows.put(
            RecordedAnswers.depthKey("parentheses", ReferenceInputs.PARENTHESES_DEPTH),
            answer(reference, ReferenceInputs.parentheses())
        );

        return rows;
    }

    private static Map<String, String> fetchAnswers(NativeReference reference) {
        Map<String, String> rows = new LinkedHashMap<>();

        for (String sql : ReferenceInputs.FETCH_STATEMENTS) {
            Answer answer = reference.parse(sql.getBytes(StandardCharsets.UTF_8));

            if (!answer.ok()) {
                throw new IllegalStateException(
                    "the native reference rejected " + sql + ": " + answer.describe()
                );
            }

            rows.put(sql, HexFormat.of().formatHex(answer.data()));
        }

        return rows;
    }

    private static String answer(NativeReference reference, String sql) {
        return reference.parse(sql.getBytes(StandardCharsets.UTF_8)).describe();
    }
}
