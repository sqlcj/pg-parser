package org.sqlcj.pgparser.internal;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * The native reference program, driven over its own request protocol.
 *
 * <p>It links the same entry layer the module exports against an unpatched libpg_query built with
 * the library's own Makefile, so a difference between its answer and the module's is a difference
 * of the WebAssembly route and nothing else.
 */
final class NativeReference implements AutoCloseable {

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

    Answer split(byte[] sql) {
        return request('S', sql);
    }

    Answer scan(byte[] sql) {
        return request('T', sql);
    }

    /** The statement locations and lengths a split answer holds, as the module reports them. */
    static int[] locations(byte[] data) {
        int[] locations = new int[data.length / 4];

        for (int i = 0; i < locations.length; i++) {
            locations[i] = (data[i * 4] & 0xff)
                | (data[i * 4 + 1] & 0xff) << 8
                | (data[i * 4 + 2] & 0xff) << 16
                | (data[i * 4 + 3] & 0xff) << 24;
        }

        return locations;
    }

    @Override
    public void close() {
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

                return Answer.of(data);
            }

            if (status == 'E') {
                int cursorPosition = readLength();
                byte[] message = new byte[readLength()];

                answers.readFully(message);

                return Answer.failure(new String(message, StandardCharsets.UTF_8), cursorPosition);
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
        return answers.read()
            | answers.read() << 8
            | answers.read() << 16
            | answers.read() << 24;
    }
}
