package org.sqlcj.pgparser.internal;

import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiPreview1;
import org.jspecify.annotations.Nullable;
import org.sqlcj.pgparser.nodes.ParseResult;
import org.sqlcj.pgparser.nodes.ScanResult;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * libpg_query 18.1.0, compiled for {@code wasm32-wasip1} and run by Chicory, reached through the
 * three entry points the module exports.
 *
 * <p>One object owns one module instance. The module is single-threaded, and PostgreSQL's parser
 * needs far more stack than a JVM thread is given by default, so every call runs on one daemon
 * thread this object owns, created with {@link #THREAD_STACK_BYTES} of stack. A caller needs no JVM
 * flag.
 *
 * <p>The answers are the module's own: protobuf bytes for a parse and a scan, statement locations
 * and lengths for a split, and a {@link PgQueryFailure} carrying PostgreSQL's message and cursor
 * position for a failure. Nothing here interprets them.
 *
 * <p>{@link #parseResult(byte[])} and {@link #scanResult(byte[])} answer with the typed tree
 * instead, read by {@link ProtobufDecoder} inside the same piece of work on the parser thread, so
 * that a tree as deep as libpg_query writes costs the caller's thread no stack.
 *
 * <p>A trap, such as the module running out of its own memory, discards the module instance it
 * happened in; the next call builds a fresh one. The object holds no mutable static state, and
 * {@link #close()} stops its thread.
 *
 * <p>This class is internal. The typed API is built on top of it.
 */
public final class PgQuery implements AutoCloseable {

    /**
     * The stack every call runs on, 64 MiB.
     *
     * <p>The module carries an 8 MiB WebAssembly stack, so PostgreSQL's own {@code
     * check_stack_depth} answers at its 2,048 kB limit, and protobuf serialization answers at its
     * depth limit of 10,000. Reaching either costs far more JVM stack than the default thread has.
     * {@code DepthTest} reads the deepest inputs the native library reads and the deepest it
     * rejects; 16 MiB is not enough for them and 32 MiB is, so the constant is 32 MiB doubled.
     */
    public static final int THREAD_STACK_BYTES = 64 * 1024 * 1024;

    /** Field offsets in the entry layer's PgParserAnswer, whose wasm32 layout the module asserts. */
    private static final int ANSWER_FAILED = 0;

    private static final int ANSWER_CURSOR_POSITION = 4;

    private static final int ANSWER_MESSAGE = 8;

    private static final int ANSWER_DATA = 12;

    private static final int ANSWER_LENGTH = 16;

    private static final byte[] NO_BYTES = new byte[0];

    private final BlockingQueue<FutureTask<?>> tasks = new ArrayBlockingQueue<>(1);

    private final Thread thread;

    private @Nullable ModuleInstance module;

    private boolean closed;

    public PgQuery() {
        this(THREAD_STACK_BYTES);
    }

    /**
     * One parser thread of the given stack size. Only the depth tests, which measure what
     * {@link #THREAD_STACK_BYTES} has to be, and the test that forces a trap use this.
     */
    PgQuery(int threadStackBytes) {
        this.thread = new Thread(null, this::serve, "pg-parser", threadStackBytes);
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * The {@code ParseResult} protobuf message libpg_query's parser produced for {@code sql}. Only
     * the tests that compare the module's own bytes with native libpg_query's use this.
     */
    byte[] parseProtobuf(byte[] sql) {
        return run(() -> data(Entry.PARSE, sql));
    }

    /** The same, for SQL encoded as UTF-8. */
    byte[] parseProtobuf(String sql) {
        return parseProtobuf(sql.getBytes(StandardCharsets.UTF_8));
    }

    /** The same message, read into the tree, on the parser thread and its stack. */
    public ParseResult parseResult(byte[] sql) {
        return run(() -> ProtobufDecoder.parseResult(data(Entry.PARSE, sql)));
    }

    /** The {@code ScanResult} protobuf message libpg_query's scanner produced for {@code sql}. */
    byte[] scan(byte[] sql) {
        return run(() -> data(Entry.SCAN, sql));
    }

    /** The same message, read into its tokens, on the parser thread and its stack. */
    public ScanResult scanResult(byte[] sql) {
        return run(() -> ProtobufDecoder.scanResult(data(Entry.SCAN, sql)));
    }

    /** The same, for SQL encoded as UTF-8. */
    byte[] scan(String sql) {
        return scan(sql.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The statements libpg_query's scanner split {@code sql} into, as its own byte offsets: two
     * values per statement, its {@code stmt_location} and then its {@code stmt_len}, in its order.
     */
    public int[] splitWithScanner(byte[] sql) {
        byte[] bytes = run(() -> data(Entry.SPLIT, sql));
        int[] locations = new int[bytes.length / 4];

        for (int i = 0; i < locations.length; i++) {
            locations[i] = (bytes[i * 4] & 0xff)
                | (bytes[i * 4 + 1] & 0xff) << 8
                | (bytes[i * 4 + 2] & 0xff) << 16
                | (bytes[i * 4 + 3] & 0xff) << 24;
        }

        return locations;
    }

    /** The same, for SQL encoded as UTF-8. */
    int[] splitWithScanner(String sql) {
        return splitWithScanner(sql.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }

            closed = true;
        }

        thread.interrupt();

        try {
            thread.join(TimeUnit.SECONDS.toMillis(10));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The data one entry point answered with, or PostgreSQL's failure. This runs on the parser
     * thread, so whatever reads the data runs there too.
     */
    private byte[] data(Entry entry, byte[] sql) {
        Answer answer = invoke(entry, sql);

        if (answer.failed()) {
            throw new PgQueryFailure(answer.message(), answer.cursorPosition());
        }

        return answer.data();
    }

    /**
     * Runs one entry point on the parser thread. A trap, which is anything other than the answer
     * the entry layer wrote, discards the module instance it happened in and is passed on.
     */
    private Answer invoke(Entry entry, byte[] sql) {
        try {
            return module().answer(entry, sql);
        } catch (RuntimeException | Error trap) {
            discard();

            throw trap;
        }
    }

    /**
     * Runs one piece of work on the parser thread. The call is synchronized, so one object serves
     * one call at a time, which is what one module instance allows.
     */
    private synchronized <T> T run(Callable<T> work) {
        if (closed) {
            throw new IllegalStateException("the parser is closed");
        }

        FutureTask<T> task = new FutureTask<>(work);
        tasks.add(task);

        try {
            return task.get();
        } catch (InterruptedException e) {
            // If the parser thread has not taken the work yet, leave the queue as it was
            // found. Either outcome of the removal is correct: removed, the work never
            // runs; already taken, it finishes on the parser thread and the next call
            // waits behind it.
            // noinspection ResultOfMethodCallIgnored
            tasks.remove(task);
            Thread.currentThread().interrupt();

            throw new IllegalStateException("interrupted while the parser thread was working", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();

            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }

            if (cause instanceof Error error) {
                throw error;
            }

            throw new IllegalStateException(cause);
        }
    }

    /** The parser thread's loop. Every module instance is built and used only here. */
    private void serve() {
        try {
            while (true) {
                tasks.take().run();
            }
        } catch (InterruptedException e) {
            // close() interrupted the thread, which is how it stops.
        } finally {
            discard();
        }
    }

    private ModuleInstance module() {
        ModuleInstance current = module;

        if (current == null) {
            current = ModuleInstance.create();
            module = current;
        }

        return current;
    }

    private void discard() {
        ModuleInstance discarded = module;
        module = null;

        if (discarded != null) {
            discarded.close();
        }
    }

    private enum Entry {

        PARSE("pg_parser_parse_protobuf", "pg_parser_free_parse_protobuf"),

        SPLIT("pg_parser_split_with_scanner", "pg_parser_free_split_with_scanner"),

        SCAN("pg_parser_scan", "pg_parser_free_scan");

        private final String entry;

        private final String release;

        Entry(String entry, String release) {
            this.entry = entry;
            this.release = release;
        }
    }

    /**
     * One module answer, as the entry layer wrote it.
     *
     * <p>The data is the array the module's own memory was read into, held as it is: this record is
     * private, it is read once by {@link #data(Entry, byte[])}, and copying every answer again would
     * double what the largest parse tree costs.
     */
    @SuppressWarnings("ArrayRecordComponent")
    private record Answer(boolean failed, int cursorPosition, String message, byte[] data) {

        static Answer of(byte[] data) {
            return new Answer(false, 0, "", data);
        }

        static Answer failure(String message, int cursorPosition) {
            return new Answer(true, cursorPosition, message, NO_BYTES);
        }
    }

    /** One instance of the compiled module, reached only from the thread that built it. */
    private static final class ModuleInstance {

        private final WasiPreview1 wasi;

        private final Memory memory;

        private final ExportFunction malloc;

        private final ExportFunction free;

        private final Map<Entry, ExportFunction> entries = new EnumMap<>(Entry.class);

        private final Map<Entry, ExportFunction> releases = new EnumMap<>(Entry.class);

        private ModuleInstance(WasiPreview1 wasi, Instance instance) {
            this.wasi = wasi;
            this.memory = instance.memory();
            this.malloc = instance.export("malloc");
            this.free = instance.export("free");

            for (Entry entry : Entry.values()) {
                entries.put(entry, instance.export(entry.entry));
                releases.put(entry, instance.export(entry.release));
            }
        }

        /** WASI reaching no file system, no environment variable, and no argument. */
        static ModuleInstance create() {
            PgQueryModule compiled = new PgQueryModule();
            WasiPreview1 wasi = WasiPreview1.builder().withOptions(WasiOptions.builder().build()).build();
            ImportValues imports = ImportValues.builder().addFunction(wasi.toHostFunctions()).build();
            Instance instance = Instance.builder(compiled.wasmModule())
                .withImportValues(imports)
                .withMachineFactory(compiled.machineFactory())
                .build();

            // The module is linked as a reactor, so its initializers run on demand.
            instance.export("_initialize").apply();

            return new ModuleInstance(wasi, instance);
        }

        Answer answer(Entry entry, byte[] input) {
            int address = (int) malloc.apply(input.length + 1L)[0];

            if (address == 0) {
                throw new IllegalStateException("the module could not allocate the input");
            }

            try {
                memory.write(address, input);
                memory.writeByte(address + input.length, (byte) 0);

                return read(entry, address);
            } finally {
                free.apply(address);
            }
        }

        private Answer read(Entry entry, int input) {
            int answer = (int) export(entries, entry).apply(input)[0];

            if (answer == 0) {
                throw new IllegalStateException("the module could not allocate its answer");
            }

            try {
                if (memory.readInt(answer + ANSWER_FAILED) != 0) {
                    return Answer.failure(
                        memory.readCString(memory.readInt(answer + ANSWER_MESSAGE)),
                        memory.readInt(answer + ANSWER_CURSOR_POSITION)
                    );
                }

                int length = memory.readInt(answer + ANSWER_LENGTH);

                return Answer.of(
                    length == 0
                        ? NO_BYTES
                        : memory.readBytes(memory.readInt(answer + ANSWER_DATA), length)
                );
            } finally {
                export(releases, entry).apply(answer);
            }
        }

        void close() {
            wasi.close();
        }

        /** The constructor exports one function per entry point, so a lookup always finds one. */
        private static ExportFunction export(Map<Entry, ExportFunction> functions, Entry entry) {
            return Objects.requireNonNull(functions.get(entry), entry::name);
        }
    }
}
