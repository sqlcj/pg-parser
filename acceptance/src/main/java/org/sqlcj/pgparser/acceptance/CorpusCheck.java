package org.sqlcj.pgparser.acceptance;

import org.sqlcj.pgparser.PgParser;
import org.sqlcj.pgparser.PgParserException;
import org.sqlcj.pgparser.internal.ProtobufDecoder;
import org.sqlcj.pgparser.nodes.ParseResult;
import org.sqlcj.pgparser.nodes.ScanResult;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A corpus of SQL, read through this library's public API, against native libpg_query's own answer
 * for each statement.
 *
 * <pre>
 * java -cp ... org.sqlcj.pgparser.acceptance.CorpusCheck &lt;reference program&gt; &lt;statements&gt;
 * </pre>
 *
 * <p>The first argument is the native reference program the library's {@code tools/build-reference.sh}
 * builds from the unpatched libpg_query archive. The second is a file holding one statement per
 * line, with {@code \\}, {@code \t}, {@code \r}, and {@code \n} escaped.
 *
 * <p>Each statement is parsed and scanned. The native answer is either protobuf bytes, which are
 * read into the same records the public API answers with, or PostgreSQL's message and cursor
 * position; the two have to agree on which, and then on the tree or on the message and position.
 * The counts and the time the public API spent parsing are printed, and any difference at all makes
 * the program exit with 1.
 *
 * <p>This depends on the published artifact alone, as a user does. The native bytes themselves are
 * read with {@code org.sqlcj.pgparser.internal.ProtobufDecoder}, which is the reader the library
 * uses for the module's own answers and is no part of its API: the check runs on the class path,
 * where that package is reachable, and reading both sides with the same reader is what makes the
 * two trees comparable at all.
 */
public final class CorpusCheck {

    private static final int DIFFERENCES_REPORTED = 20;

    private final PgParser parser = new PgParser();

    private final NativeReference reference;

    private final List<String> differences = new ArrayList<>();

    private int statements;

    private int comparisons;

    private long parseNanos;

    private CorpusCheck(Path program) {
        this.reference = new NativeReference(program);
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("usage: CorpusCheck <native reference program> <statements file>");
            System.exit(2);
        }

        CorpusCheck check = new CorpusCheck(Path.of(args[0]));
        int status;

        try {
            status = check.run(Path.of(args[1]));
        } finally {
            check.close();
        }

        System.exit(status);
    }

    private int run(Path file) throws IOException {
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String sql = unescape(line);

            statements++;
            compareParse(sql);
            compareScan(sql);
        }

        System.out.println("statements:  " + statements);
        System.out.println("comparisons: " + comparisons);
        System.out.println("differences: " + differences.size());
        System.out.printf(
            "public-API parse time: %.3f ms per statement, %.1f s in total%n",
            parseNanos / 1e6 / Math.max(statements, 1),
            parseNanos / 1e9
        );

        differences.stream().limit(DIFFERENCES_REPORTED).forEach(System.out::println);

        return differences.isEmpty() ? 0 : 1;
    }

    private void compareParse(String sql) {
        Answer expected = reference.parse(sql.getBytes(StandardCharsets.UTF_8));
        ParseResult answer;
        long started = System.nanoTime();

        comparisons++;

        try {
            answer = parser.parse(sql);
            parseNanos += System.nanoTime() - started;
        } catch (PgParserException failure) {
            parseNanos += System.nanoTime() - started;
            compareFailure("parse", sql, expected, failure);

            return;
        }

        if (expected.bytes() == null) {
            difference("parse", sql, "native " + expected.describe() + ", the public API read the SQL");
        } else if (!ProtobufDecoder.parseResult(expected.bytes()).equals(answer)) {
            difference("parse", sql, "the tree differs from the one native libpg_query's bytes hold");
        }
    }

    private void compareScan(String sql) {
        Answer expected = reference.scan(sql.getBytes(StandardCharsets.UTF_8));
        ScanResult answer;

        comparisons++;

        try {
            answer = parser.scan(sql);
        } catch (PgParserException failure) {
            compareFailure("scan", sql, expected, failure);

            return;
        }

        if (expected.bytes() == null) {
            difference("scan", sql, "native " + expected.describe() + ", the public API read the SQL");
        } else if (!ProtobufDecoder.scanResult(expected.bytes()).equals(answer)) {
            difference("scan", sql, "the tokens differ from the ones native libpg_query's bytes hold");
        }
    }

    private void compareFailure(String what, String sql, Answer expected, PgParserException failure) {
        if (expected.bytes() != null) {
            difference(
                what, sql, "native " + expected.describe() + ", the public API reported " + failure.getMessage()
            );

            return;
        }

        if (!expected.message().equals(failure.getMessage()) || expected.cursorPosition() != failure.cursorPosition()) {
            difference(
                what,
                sql,
                "native " + expected.describe() + ", the public API reported at " + failure.cursorPosition() + ": "
                    + failure.getMessage()
            );
        }
    }

    private void difference(String what, String sql, String detail) {
        differences.add("statement " + statements + " " + what + ": " + detail + "\n    " + oneLine(sql));
    }

    private void close() {
        parser.close();
        reference.close();
    }

    private static String oneLine(String sql) {
        String text = sql.replace("\n", " ").replace("\t", " ").replace("\r", " ");

        return text.length() > 120 ? text.substring(0, 120) + "..." : text;
    }

    /** The escapes the statement file uses: {@code \\}, {@code \t}, {@code \r}, and {@code \n}. */
    private static String unescape(String line) {
        StringBuilder text = new StringBuilder(line.length());

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);

            if (c != '\\' || i + 1 == line.length()) {
                text.append(c);

                continue;
            }

            char escaped = line.charAt(++i);

            switch (escaped) {
                case '\\' -> text.append('\\');
                case 't' -> text.append('\t');
                case 'r' -> text.append('\r');
                case 'n' -> text.append('\n');
                default -> throw new IllegalArgumentException("unknown escape \\" + escaped);
            }
        }

        return text.toString();
    }

    /** One native answer: the bytes libpg_query produced, or the failure it reported. */
    private record Answer(byte[] bytes, String message, int cursorPosition) {

        String describe() {
            return bytes == null ? "error at " + cursorPosition + ": " + message : "ok " + bytes.length + " bytes";
        }
    }

    /** The native reference program, driven over its own request protocol. */
    private static final class NativeReference {

        private final Process process;

        private final OutputStream requests;

        private final DataInputStream answers;

        NativeReference(Path program) {
            try {
                this.process = new ProcessBuilder(program.toString())
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .start();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }

            this.requests = process.getOutputStream();
            this.answers = new DataInputStream(process.getInputStream());
        }

        Answer parse(byte[] sql) {
            return request('P', sql);
        }

        Answer scan(byte[] sql) {
            return request('T', sql);
        }

        void close() {
            try {
                requests.write('Q');
                requests.flush();
                requests.close();

                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (IOException e) {
                process.destroyForcibly();
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }

        private Answer request(char operation, byte[] sql) {
            try {
                requests.write(operation);
                writeLength(sql.length);
                requests.write(sql);
                requests.flush();

                int status = answers.read();

                if (status == 'K') {
                    byte[] data = new byte[readLength()];

                    answers.readFully(data);

                    return new Answer(data, null, 0);
                }

                if (status == 'E') {
                    int cursorPosition = readLength();
                    byte[] message = new byte[readLength()];

                    answers.readFully(message);

                    return new Answer(null, new String(message, StandardCharsets.UTF_8), cursorPosition);
                }

                throw new IllegalStateException("the native reference answered " + status);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private void writeLength(int length) throws IOException {
            for (int i = 0; i < 4; i++) {
                requests.write(length >>> (8 * i) & 0xff);
            }
        }

        private int readLength() throws IOException {
            return answers.read() | answers.read() << 8 | answers.read() << 16 | answers.read() << 24;
        }
    }
}
