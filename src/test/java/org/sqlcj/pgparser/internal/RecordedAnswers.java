package org.sqlcj.pgparser.internal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The native answers recorded once in this repository, as a two-column table of an input key and
 * the answer taken for it. {@code AnswerRecorder} writes the files and the default build's tests
 * read them, so those tests need no C compiler.
 */
final class RecordedAnswers {

    static final String DEPTH = "depth-answers.tsv";

    static final String FETCH = "fetch-answers.tsv";

    private RecordedAnswers() {
    }

    static Map<String, String> read(String name) {
        Map<String, String> rows = new LinkedHashMap<>();

        try (InputStream in = RecordedAnswers.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("no recorded answers in " + name);
            }

            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));

            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }

                int tab = line.indexOf('\t');

                if (tab < 0) {
                    throw new IllegalStateException(name + " holds a row without a tab: " + line);
                }

                rows.put(line.substring(0, tab), line.substring(tab + 1));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        return rows;
    }

    static void write(Path file, String header, Map<String, String> rows) {
        StringBuilder text = new StringBuilder(header);

        rows.forEach((key, value) -> text.append(key).append('\t').append(value).append('\n'));

        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String depthKey(String kind, int size) {
        return kind + ":" + size;
    }
}
