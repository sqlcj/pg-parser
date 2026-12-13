package org.sqlcj.pgparser.internal;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.sqlcj.pgparser.PgParser;
import org.sqlcj.pgparser.PgParserException;
import org.sqlcj.pgparser.nodes.ParseResult;
import org.sqlcj.pgparser.nodes.ScanResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every answer the module gives, against native libpg_query's.
 *
 * <p>The {@code reference} Maven profile builds the native reference program from the unpatched
 * archive and names it here, so the default build skips this class and needs no C compiler. The
 * profile reads libpg_query's own regression SQL: each file's split, each statement's parse, and
 * each file's scan. {@code pgparser.reference.statements} names an optional extra file holding one
 * statement per line, with {@code \\}, {@code \t}, {@code \r}, and {@code \n} escaped; each of those
 * statements is parsed and scanned on its own.
 *
 * <p>Every parse and scan answer is compared three times: the module's bytes against the native
 * bytes, the native bytes written back from the tree they read as, and the public API's own typed
 * answer against the tree the native bytes read as. The second shows that the generated records
 * hold exactly what libpg_query wrote, and the third that nothing between the module and the API
 * changes it.
 *
 * <p>Both tree comparisons are made only for SQL that survives UTF-8. A protobuf {@code string}
 * field is UTF-8 by definition, libpg_query copies the SQL's own bytes into one without looking,
 * and this library reads a field as a Java {@code String} and takes its SQL as one; libpg_query's
 * regression SQL holds one file that is win1252, whose bytes the module still reads exactly.
 */
@EnabledIfSystemProperty(named = "pgparser.reference.program", matches = ".+")
class NativeReferenceTest {

    private static final int DIFFERENCES_REPORTED = 20;

    private static PgQuery pgQuery;

    private static PgParser parser;

    private static NativeReference reference;

    private final List<String> differences = new ArrayList<>();

    private int comparisons;

    @BeforeAll
    static void start() {
        pgQuery = new PgQuery();
        parser = new PgParser();
        reference = new NativeReference(Path.of(System.getProperty("pgparser.reference.program")));
    }

    @AfterAll
    static void stop() {
        reference.close();
        parser.close();
        pgQuery.close();
    }

    @Test
    @EnabledIfSystemProperty(named = "pgparser.reference.regress", matches = ".+")
    void readsTheRegressionSqlOfLibpgQueryAsNativeLibpgQueryDoes() throws IOException {
        Path directory = Path.of(System.getProperty("pgparser.reference.regress"));
        List<Path> files;

        try (Stream<Path> entries = Files.list(directory)) {
            files = entries.filter(path -> path.toString().endsWith(".sql"))
                .sorted(Comparator.comparing(Path::getFileName))
                .toList();
        }

        assertEquals(233, files.size(), "libpg_query 18.1.0 ships 233 regression files");

        for (Path file : files) {
            compareFile(file);
        }

        report();
    }

    @Test
    @EnabledIfSystemProperty(named = "pgparser.reference.statements", matches = ".+")
    void readsTheNamedStatementsAsNativeLibpgQueryDoes() throws IOException {
        Path file = Path.of(System.getProperty("pgparser.reference.statements"));
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);

        assertFalse(lines.isEmpty(), file + " holds no statement");

        for (int i = 0; i < lines.size(); i++) {
            byte[] sql = unescape(lines.get(i)).getBytes(StandardCharsets.UTF_8);
            String where = file.getFileName() + " line " + (i + 1);

            Answer parsed = reference.parse(sql);
            Answer scanned = reference.scan(sql);

            compare(where + " parse", () -> pgQuery.parseProtobuf(sql), parsed);
            compareTree(where + " parse", Tree.PARSE, sql, parsed);
            compare(where + " scan", () -> pgQuery.scan(sql), scanned);
            compareTree(where + " scan", Tree.SCAN, sql, scanned);
        }

        report();
    }

    private void compareFile(Path file) throws IOException {
        byte[] text = Files.readAllBytes(file);
        String name = file.getFileName().toString();
        Answer referenceSplit = reference.split(text);

        compare(name + " split", () -> toBytes(pgQuery.splitWithScanner(text)), referenceSplit);

        if (referenceSplit.ok()) {
            int[] locations = NativeReference.locations(referenceSplit.data());

            for (int i = 0; i < locations.length; i += 2) {
                byte[] statement = Arrays.copyOfRange(
                    text,
                    locations[i],
                    locations[i] + locations[i + 1]
                );

                String where = name + " statement " + (i / 2 + 1) + " at " + locations[i];
                Answer parsed = reference.parse(statement);

                compare(where, () -> pgQuery.parseProtobuf(statement), parsed);
                compareTree(where, Tree.PARSE, statement, parsed);
            }
        }

        Answer scanned = reference.scan(text);

        compare(name + " scan", () -> pgQuery.scan(text), scanned);
        compareTree(name + " scan", Tree.SCAN, text, scanned);
    }

    private void compare(String where, Answer.ModuleCall call, Answer expected) {
        Answer answer;

        try {
            answer = Answer.from(call);
        } catch (RuntimeException | Error trap) {
            differences.add(where + ": the module trapped with " + trap);
            comparisons++;

            return;
        }

        comparisons++;

        if (answer.differsFrom(expected)) {
            differences.add(
                where + ":\n    native " + expected.describe() + "\n    module " + answer.describe()
            );
        }
    }

    /**
     * The native answer, read into the tree: it has to write back to the same bytes, and the public
     * API has to answer with the same tree, or with the same message and position.
     */
    private void compareTree(String where, Tree tree, byte[] sql, Answer expected) {
        String text = new String(sql, StandardCharsets.UTF_8);

        if (!Arrays.equals(sql, text.getBytes(StandardCharsets.UTF_8))) {
            // SQL that is not UTF-8 is the module's alone: a protobuf string field is
            // UTF-8 by definition, libpg_query copies the SQL's own bytes into one
            // without looking, and this library's String and its public API are UTF-8.
            return;
        }

        if (expected.ok()) {
            byte[] again = tree.write(tree.read(expected.data()));

            comparisons++;

            if (!Arrays.equals(expected.data(), again)) {
                differences.add(
                    where + " written back from its tree:\n    native " + expected.describe()
                        + "\n    written " + Answer.of(again).describe()
                );
            }
        }

        Object answer;

        comparisons++;

        try {
            answer = tree.api(text);
        } catch (PgParserException failure) {
            Answer failed = Answer.failure(failure.getMessage(), failure.cursorPosition());

            if (failed.differsFrom(expected)) {
                differences.add(
                    where + " through the public API:\n    native " + expected.describe()
                        + "\n    public " + failed.describe()
                );
            }

            return;
        }

        if (!expected.ok()) {
            differences.add(
                where + " through the public API:\n    native " + expected.describe()
                    + "\n    public read the SQL instead"
            );

            return;
        }

        if (!tree.read(expected.data()).equals(answer)) {
            differences.add(where + " through the public API: the tree differs from the native one");
        }
    }

    private void report() {
        assertTrue(comparisons > 0, "nothing was compared");
        System.out.println(
            "compared " + comparisons + " answers with native libpg_query, "
                + differences.size() + " differ"
        );
        assertEquals(
            List.of(),
            differences.stream().limit(DIFFERENCES_REPORTED).toList(),
            differences.size() + " of " + comparisons + " answers differ from native libpg_query"
        );
    }

    private static byte[] toBytes(int[] locations) {
        byte[] bytes = new byte[locations.length * 4];

        for (int i = 0; i < locations.length; i++) {
            for (int b = 0; b < 4; b++) {
                bytes[i * 4 + b] = (byte) (locations[i] >>> (8 * b));
            }
        }

        return bytes;
    }

    /** The two answers that carry a tree, each read, written, and asked for through the API. */
    private enum Tree {

        PARSE {

            @Override
            Object read(byte[] message) {
                return ProtobufDecoder.parseResult(message);
            }

            @Override
            byte[] write(Object tree) {
                return ProtobufEncoder.parseResult((ParseResult) tree);
            }

            @Override
            Object api(String sql) {
                return parser.parse(sql);
            }
        },

        SCAN {

            @Override
            Object read(byte[] message) {
                return ProtobufDecoder.scanResult(message);
            }

            @Override
            byte[] write(Object tree) {
                return ProtobufEncoder.scanResult((ScanResult) tree);
            }

            @Override
            Object api(String sql) {
                return parser.scan(sql);
            }
        };

        abstract Object read(byte[] message);

        abstract byte[] write(Object tree);

        abstract Object api(String sql);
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
                default -> throw new UncheckedIOException(
                    new IOException("unknown escape \\" + escaped)
                );
            }
        }

        return text.toString();
    }
}
