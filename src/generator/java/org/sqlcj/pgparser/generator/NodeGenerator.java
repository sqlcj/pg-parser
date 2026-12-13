package org.sqlcj.pgparser.generator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes PostgreSQL's parse tree, as libpg_query's {@code pg_query.proto} defines it, as Java 17
 * source: one record per message, one enum per enum, and the protobuf reader and writer for them.
 *
 * <p>The build runs this file with the JDK's source launcher, so the library needs no build-tool
 * module and no published generator, and building it needs only a JDK:
 *
 * <pre>
 * java src/generator/java/org/sqlcj/pgparser/generator/NodeGenerator.java \
 *     src/main/proto/pg_query.proto target/generated-sources/pg-query main
 * java src/generator/java/org/sqlcj/pgparser/generator/NodeGenerator.java \
 *     src/main/proto/pg_query.proto target/generated-test-sources/pg-query test
 * </pre>
 *
 * <p>{@code main} writes the node package and {@code org.sqlcj.pgparser.internal.ProtobufDecoder};
 * {@code test} writes {@code org.sqlcj.pgparser.internal.ProtobufEncoder}, which exists only so
 * that a test can show that the records hold exactly what libpg_query wrote.
 *
 * <p>The output is deterministic: every type, member, and case is written in {@code
 * pg_query.proto}'s own order. Nothing is guessed. The generator fails on a construct it does not
 * understand inside a message it generates, on a field name that is a Java keyword, and on a type
 * name that would collide with {@code java.lang} or with the {@code java.util.List} the generated
 * sources import.
 *
 * <p>One thing is added to what the file says, and only one: an enum that names a token after the
 * character it is, which is PostgreSQL's own set of scanner tokens, is given a constant for every
 * character code from 1 to 255. PostgreSQL's scanner answers with any character it does not
 * otherwise match, a proto3 enum is open, and libpg_query writes codes the file does not name.
 */
public final class NodeGenerator {

    /** The package the tree lives in. */
    private static final String NODES_PACKAGE = "org.sqlcj.pgparser.nodes";

    /** The package the reader and the writer live in. */
    private static final String INTERNAL_PACKAGE = "org.sqlcj.pgparser.internal";

    /** JSpecify's annotation, which every generated source states its nullness with. */
    private static final String NULLABLE_IMPORT = "import org.jspecify.annotations.Nullable;\n\n";

    /** The messages the generated types have to be reachable from. */
    private static final List<String> ROOTS = List.of("ParseResult", "ScanResult");

    /**
     * The message the summary function answers with. It is reachable from nothing this library
     * calls, and it is the only message in the file that uses a map and nested declarations, so it
     * is skipped by brace matching rather than parsed.
     */
    private static final String SKIPPED = "SummaryResult";

    /**
     * The only names {@code pg_query.proto} gives that a generated source cannot use: four would
     * shadow a {@code java.lang} type and {@code List} would shadow the {@code java.util.List} the
     * generated sources import.
     */
    private static final Map<String, String> RENAMED = Map.of(
        "Integer",
        "IntegerValue",
        "Float",
        "FloatValue",
        "Boolean",
        "BooleanValue",
        "String",
        "StringValue",
        "List",
        "NodeList"
    );

    private static final Set<String> JAVA_KEYWORDS = Set.of(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
        "continue", "default", "do", "double", "else", "enum", "extends", "false", "final",
        "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
        "interface", "long", "native", "new", "null", "package", "private", "protected", "public",
        "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw",
        "throws", "transient", "true", "try", "void", "volatile", "while"
    );

    /** Proto's scalar types, as the Java type each one reads as. */
    private static final Map<String, String> SCALARS = Map.of(
        "bool",
        "boolean",
        "string",
        "String",
        "int32",
        "int",
        "uint32",
        "int",
        "int64",
        "long",
        "uint64",
        "long",
        "double",
        "double"
    );

    private static final int LINE_WIDTH = 116;

    private final Proto proto;

    private NodeGenerator(Proto proto) {
        this.proto = proto;
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException("usage: NodeGenerator <pg_query.proto> <output directory> main|test");
        }

        Path output = Path.of(args[1]);
        NodeGenerator generator = new NodeGenerator(Proto.read(Path.of(args[0])));

        switch (args[2]) {
            case "main" -> generator.writeMain(output);
            case "test" -> generator.writeTest(output);
            default -> throw new IllegalArgumentException("the third argument is main or test, not " + args[2]);
        }
    }

    // --- the files ---------------------------------------------------

    private void writeMain(Path output) throws IOException {
        clear(output.resolve(NODES_PACKAGE.replace('.', '/')));
        clear(output.resolve(INTERNAL_PACKAGE.replace('.', '/')));

        write(output, NODES_PACKAGE, "package-info", nodesPackageInfo());

        for (Message message : proto.messages()) {
            if (!proto.reachable().contains(message.name())) {
                continue;
            }

            write(
                output, NODES_PACKAGE, javaName(message.name()), message.isNode() ? nodeInterface() : record(message)
            );
        }

        for (EnumType type : proto.enums()) {
            write(output, NODES_PACKAGE, javaName(type.name()), enumType(type));
        }

        write(output, INTERNAL_PACKAGE, "ProtobufDecoder", decoder());
    }

    private void writeTest(Path output) throws IOException {
        clear(output.resolve(INTERNAL_PACKAGE.replace('.', '/')));
        write(output, INTERNAL_PACKAGE, "ProtobufEncoder", encoder());
    }

    private static void clear(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }

        try (var entries = Files.list(directory)) {
            for (Path entry : entries.sorted().toList()) {
                Files.delete(entry);
            }
        }
    }

    private static void write(Path output, String packageName, String name, String source) throws IOException {
        Path file = output.resolve(packageName.replace('.', '/')).resolve(name + ".java");

        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
    }

    // --- the node package --------------------------------------------

    private String nodesPackageInfo() {
        return header()
            + """
                /**
                 * PostgreSQL's parse tree, as libpg_query's {@code pg_query.proto} defines it: one record per
                 * message, one enum per enum, and {@link org.sqlcj.pgparser.nodes.Node} as the sealed interface
                 * every reference to a parse node has.
                 *
                 * <p>Every name is PostgreSQL's own, so a type here is read against PostgreSQL's
                 * {@code src/include/nodes} headers. Five names are the exception: {@code Integer},
                 * {@code Float}, {@code Boolean}, {@code String}, and {@code List} would shadow a
                 * {@code java.lang} or {@code java.util} type, so they are {@code IntegerValue},
                 * {@code FloatValue}, {@code BooleanValue}, {@code StringValue}, and {@code NodeList}.
                 *
                 * <p>Every package here is {@code @NullMarked}, so a component is {@code null} only where it
                 * says {@code @Nullable}. What the values mean:
                 *
                 * <ul>
                 * <li><b>A {@code null} record</b> is a C {@code NULL} pointer: the node is absent. A
                 * {@code null} element of a {@code List<@Nullable Node>} is a {@code NULL} in that
                 * PostgreSQL list, which the grammar writes for an omitted item; {@code SELECT
                 * DISTINCT}'s {@code distinctClause} is one element long and holds {@code null}.
                 * <li><b>A list is never {@code null}</b>. An absent or empty PostgreSQL list is an empty
                 * list, and every list is unmodifiable.
                 * <li><b>A {@code String} is never {@code null}</b>. libpg_query writes nothing for a
                 * {@code NULL} string, which reads back as {@code ""}.
                 * <li><b>An enum</b> whose field libpg_query did not write is the constant numbered 0, which
                 * is PostgreSQL's own undefined value. {@link org.sqlcj.pgparser.nodes.Token} also
                 * names every character code from 1 to 255, because PostgreSQL's scanner answers
                 * with a character it does not otherwise match as a token of its own.
                 * <li><b>A location</b> is a byte offset into the SQL text as UTF-8, or {@code -1} where
                 * PostgreSQL has no location. {@code ScanToken}'s {@code start} and {@code end} are byte
                 * offsets too.
                 * <li><b>An unsigned field</b> ({@code uint32} in {@code pg_query.proto}, such as an
                 * {@code Oid}) reads as a Java {@code int} holding its bits, so a value above
                 * {@code 2^31 - 1} is negative; read it with {@link java.lang.Integer#toUnsignedLong(int)}.
                 * A {@code uint64} field, such as a bitmapset member, reads as a {@code long} the same way.
                 * </ul>
                 */
                @NullMarked
                """
            + "package " + NODES_PACKAGE + ";\n\n"
            + "import org.jspecify.annotations.NullMarked;\n";
    }

    private String nodeInterface() {
        List<String> alternatives = new ArrayList<>();

        for (Field alternative : proto.node().oneofs().get(0).alternatives()) {
            alternatives.add(javaName(alternative.type()));
        }

        return header()
            + "package " + NODES_PACKAGE + ";\n\n"
            + """
                /**
                 * PostgreSQL's {@code Node}, the tagged union every reference to a parse node has: exactly one
                 * of the records below, which is what {@code pg_query.proto}'s {@code Node} message holds.
                 *
                 * <p>A reference that is a C {@code NULL} pointer reads as {@code null} rather than as a
                 * {@code Node} with nothing in it.
                 */
                """
            + wrap("public sealed interface Node permits " + String.join(", ", alternatives) + " {")
            + "}\n";
    }

    private String record(Message message) {
        StringBuilder source = new StringBuilder(header());
        List<String> components = new ArrayList<>();
        List<String> params = new ArrayList<>();
        boolean usesList = false;
        boolean usesNullable = false;

        for (Member member : message.members()) {
            if (member instanceof Oneof oneof) {
                components.add("@Nullable " + capitalize(oneof.name()) + " " + component(oneof.name()));
                usesNullable = true;
            } else {
                Field field = (Field) member;
                String type = componentType(field, message);

                components.add(type + " " + component(field.protoName()));
                usesList |= field.repeated();
                usesNullable |= type.contains("@Nullable");
            }

            params.add(paramDoc(message, member));
        }

        source.append("package ").append(NODES_PACKAGE).append(";\n\n");

        if (usesNullable) {
            source.append(NULLABLE_IMPORT);
        }

        if (usesList) {
            source.append("import java.util.List;\n\n");
        }

        List<String> interfaces = implemented(message);

        // Only a Node alternative is one of PostgreSQL's parse nodes; ParseResult,
        // ScanResult, and ScanToken are libpg_query's own answers.
        source.append(
            typeDoc(
                message.name(),
                proto.nodeAlternatives().contains(message.name()) ? "parse node" : "",
                "",
                params
            )
        );
        source.append(
            wrap(
                "public record " + javaName(message.name()) + "(" + String.join(", ", components) + ")"
                    + (interfaces.isEmpty() ? "" : " implements " + String.join(", ", interfaces)) + " {"
            )
        );

        for (Member member : message.members()) {
            if (member instanceof Oneof oneof) {
                source.append('\n').append(oneofInterface(message, oneof));
            }
        }

        return source.append("}\n").toString();
    }

    /** The sealed interface a {@code oneof} other than {@code Node}'s becomes, inside its record. */
    private String oneofInterface(Message message, Oneof oneof) {
        List<String> alternatives = new ArrayList<>();

        for (Field alternative : oneof.alternatives()) {
            alternatives.add(javaName(alternative.type()));
        }

        return "    /**\n"
            + "     * The value a {@code " + message.name() + "} holds, which is exactly one of the records below:\n"
            + "     * {@code pg_query.proto}'s {@code " + oneof.name() + "} oneof in its {@code " + message.name()
            + "} message.\n"
            + "     */\n"
            + wrap(
                "    public sealed interface " + capitalize(oneof.name()) + " permits "
                    + String.join(", ", alternatives) + " {"
            )
            + "    }\n";
    }

    private List<String> implemented(Message message) {
        List<String> interfaces = new ArrayList<>();

        if (proto.nodeAlternatives().contains(message.name())) {
            interfaces.add("Node");
        }

        String oneof = proto.oneofAlternatives().get(message.name());

        if (oneof != null) {
            interfaces.add(oneof);
        }

        return interfaces;
    }

    private String enumType(EnumType type) {
        StringBuilder source = new StringBuilder(header());
        List<EnumConstant> constants = type.generated();

        source.append("package ").append(NODES_PACKAGE).append(";\n\n");
        source.append(
            typeDoc(
                type.name(),
                "enumeration",
                type.isCharacterTokens() ? CHARACTER_TOKENS_NOTE : ""
            )
        );

        source.append("public enum ").append(javaName(type.name())).append(" {\n");

        for (int i = 0; i < constants.size(); i++) {
            EnumConstant constant = constants.get(i);

            source.append("\n    /** {@code ")
                .append(constant.name())
                .append("}, numbered ")
                .append(constant.number())
                .append(constant.declared() ? " in {@code pg_query.proto}. */\n" : ", a character token. */\n");
            source.append("    ")
                .append(constant.name())
                .append('(')
                .append(constant.number())
                .append(i == constants.size() - 1 ? ");\n" : "),\n");
        }

        return source.append("""

                private final int number;

                %s(int number) {
                    this.number = number;
                }

                /**
                 * The number {@code pg_query.proto} gives this constant, which the wire format holds.
                 *
                 * @return this constant's own number
                 */
                public int number() {
                    return number;
                }
            }
            """.formatted(javaName(type.name())))
            .toString();
    }

    private String typeDoc(String protoName, String what, String note) {
        return typeDoc(protoName, what, note, List.of());
    }

    private String typeDoc(String protoName, String what, String note, List<String> params) {
        String renamed = RENAMED.get(protoName);

        return "/**\n"
            + " * PostgreSQL's {@code " + protoName + "}" + (what.isEmpty() ? "" : " " + what)
            + ", as {@code pg_query.proto}'s {@code " + protoName + "} "
            + ("enumeration".equals(what) ? "enum" : "message") + ".\n"
            + (renamed == null ? ""
                : " *\n * <p>Named {@code " + renamed + "} here, because {@code " + protoName
                    + "} would shadow a Java type.\n")
            + (note.isEmpty() ? "" : " *\n" + note)
            + (params.isEmpty() ? "" : " *\n" + String.join("", params))
            + " */\n";
    }

    /**
     * One {@code @param} tag: the component's own field in {@code pg_query.proto}, and what a
     * {@code null} means wherever the component or an element of it is {@code @Nullable}.
     */
    private String paramDoc(Message message, Member member) {
        if (member instanceof Oneof oneof) {
            return paramDoc(
                component(oneof.name()),
                "{@code pg_query.proto}'s {@code " + oneof.name() + "} oneof in its {@code "
                    + message.name() + "} message, or {@code null} where PostgreSQL's own field holds "
                    + "no node"
            );
        }

        Field field = (Field) member;
        String what = "{@code pg_query.proto}'s {@code " + field.protoName() + "} field";

        if (!field.repeated() && proto.messagesByName().containsKey(field.type())) {
            what += ", or {@code null} where it is a C {@code NULL} pointer and the node is absent";
        } else if (field.repeated() && "Node".equals(field.type())) {
            what += ", whose {@code null} element is a {@code NULL} in that PostgreSQL list";
        }

        return paramDoc(component(field.protoName()), what);
    }

    /**
     * The tag itself, wrapped at the formatter's line width. An inline {@code @code} tag is one
     * word, so that no line break falls inside one.
     */
    private static String paramDoc(String name, String what) {
        StringBuilder tag = new StringBuilder();
        StringBuilder line = new StringBuilder(" * @param " + name);

        for (String word : words(what)) {
            if (line.length() + 1 + word.length() > LINE_WIDTH) {
                tag.append(line).append('\n');
                line = new StringBuilder(" *    ");
            }

            line.append(' ').append(word);
        }

        return tag.append(line).append('\n').toString();
    }

    /** The text as words, with every inline {@code @code} tag held together as one. */
    private static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        int open = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            if (c == ' ' && open == 0) {
                words.add(word.toString());
                word.setLength(0);

                continue;
            }

            if (c == '{') {
                open++;
            } else if (c == '}') {
                open--;
            }

            word.append(c);
        }

        words.add(word.toString());

        return words;
    }

    /** What a reader of the generated scanner-token enum has to know, as part of its own doc. */
    private static final String CHARACTER_TOKENS_NOTE = """
         * <p>PostgreSQL's scanner answers with a character it does not otherwise match as the token
         * with that character's own code, and a proto3 enum is open, so libpg_query writes numbers
         * {@code pg_query.proto} does not name: 123 for an opening brace and 125 for a closing one,
         * both of which its own regression SQL holds. Every code from 1 to 255 is named here, the
         * way the file itself names the characters PostgreSQL's grammar does use, so that no token
         * this library reads is one it cannot name or write back: 123 is {@code ASCII_123}.
        """;

    // --- the reader --------------------------------------------------

    private String decoder() {
        StringBuilder source = new StringBuilder(header());

        source.append("package ").append(INTERNAL_PACKAGE).append(";\n\n");
        source.append("import ").append(NODES_PACKAGE).append(".*;\n");
        source.append("import org.jspecify.annotations.Nullable;\n\n");
        source.append("""
            import java.nio.charset.StandardCharsets;
            import java.util.ArrayList;
            import java.util.Collections;
            import java.util.List;

            /**
             * libpg_query's protobuf answers, read into the records in {@code %s}.
             *
             * <p>Generated from {@code pg_query.proto}, so it reads exactly the fields that file defines
             * and nothing else: an unknown field number, a wire type that does not match the field, an
             * unknown enum number, and input that ends inside a field are all errors. Both packed and
             * unpacked repeated scalars are read, because the wire format allows either.
             *
             * <p>This class is internal. Reading a tree costs about as much stack as the tree is deep, so
             * call it on a thread that has the stack for it; the library's own parser thread does.
             */
            public final class ProtobufDecoder {

                private ProtobufDecoder() {
                }

            """.formatted(NODES_PACKAGE));

        for (String root : ROOTS) {
            source.append("""
                    /** The {@code %1$s} message in {@code message}. */
                    public static %1$s %2$s(byte[] message) {
                        return read%1$s(new Reader(message), message.length);
                    }

                """.formatted(root, lowerFirst(root)));
        }

        for (Message message : proto.messages()) {
            if (proto.reachable().contains(message.name())) {
                source.append(readMessage(message));
            }
        }

        for (EnumType type : proto.enums()) {
            if (proto.usedEnums().contains(type.name())) {
                source.append(readEnum(type));
            }
        }

        source.append("""
                /**
                 * A repeated {@code uint64}, packed or not. It answers with the list it was given where
                 * a packed field holds nothing, so that no message allocates a list it has no element
                 * for.
                 */
                private static @Nullable List<Long> readUint64List(Reader in, int tag, @Nullable List<Long> values) {
                    if (in.wireType(tag) != 2) {
                        return add(values, in.int64(tag));
                    }

                    int end = in.limit(tag);
                    @Nullable List<Long> packed = values;

                    while (in.before(end)) {
                        packed = add(packed, in.varint());
                    }

                    return packed;
                }

                /**
                 * One more element of a repeated field, in a list built on first use, so that a message
                 * without the field allocates nothing. The element itself is nullable, because an
                 * element of a {@code repeated Node} is.
                 */
                private static <T extends @Nullable Object> List<T> add(@Nullable List<T> values, T value) {
                    List<T> target = values == null ? new ArrayList<>() : values;

                    target.add(value);

                    return target;
                }

                /** A repeated field is never {@code null} and never modifiable. */
                private static <T extends @Nullable Object> List<T> list(@Nullable List<T> values) {
                    return values == null ? List.of() : Collections.unmodifiableList(values);
                }

            """);
        source.append(READER);

        return source.append("}\n").toString();
    }

    private String readMessage(Message message) {
        String java = javaName(message.name());
        StringBuilder source = new StringBuilder();
        List<String> arguments = new ArrayList<>();

        source.append("    private static ")
            .append(message.isNode() ? "@Nullable " : "")
            .append(java)
            .append(" read")
            .append(java)
            .append("(Reader in, int messageEnd) {\n");

        for (Member member : message.members()) {
            if (member instanceof Oneof oneof) {
                // A nested interface is annotated on its own name: Owner.@Nullable Nested.
                source.append("        ")
                    .append(
                        message.isNode()
                            ? "@Nullable Node"
                            : javaName(message.name()) + ".@Nullable " + capitalize(oneof.name())
                    )
                    .append(' ')
                    .append(component(oneof.name()))
                    .append(" = null;\n");
                arguments.add(component(oneof.name()));
            } else {
                Field field = (Field) member;

                source.append("        ")
                    .append(localType(field, message))
                    .append(' ')
                    .append(component(field.protoName()))
                    .append(" = ")
                    .append(initial(field))
                    .append(";\n");
                arguments.add(
                    field.repeated()
                        ? "list(" + component(field.protoName()) + ")"
                        : component(field.protoName())
                );
            }
        }

        if (message.fields().isEmpty()) {
            source.append("        if (in.before(messageEnd)) {\n")
                .append("            throw in.unknownField(in.tag(), \"")
                .append(message.name())
                .append("\");\n")
                .append("        }\n");
        } else {
            source.append(message.members().isEmpty() ? "" : "\n");
            source.append("        while (in.before(messageEnd)) {\n");
            source.append("            int tag = in.tag();\n\n");
            source.append("            switch (tag >>> 3) {\n");

            for (Field field : message.fields()) {
                source.append("                case ")
                    .append(field.number())
                    .append(" -> ")
                    .append(read(message, field))
                    .append(";\n");
            }

            source.append("                default -> throw in.unknownField(tag, \"")
                .append(message.name())
                .append("\");\n");
            source.append("            }\n");
            source.append("        }\n");
        }

        source.append('\n');

        if (message.isNode()) {
            source.append("        return node;\n");
        } else {
            source.append(wrap("        return new " + java + "(" + String.join(", ", arguments) + ");"));
        }

        return source.append("    }\n\n").toString();
    }

    /** The expression that reads one field, assigned to the component it belongs to. */
    private String read(Message message, Field field) {
        String target = component(message.oneofOf(field) == null ? field.protoName() : message.oneofOf(field).name());
        String value;

        if (proto.messagesByName().containsKey(field.type())) {
            value = "read" + javaName(field.type()) + "(in, in.limit(tag))";
        } else if (proto.enumsByName().containsKey(field.type())) {
            value = "read" + javaName(field.type()) + "(in.enumNumber(tag))";
        } else {
            value = switch (scalar(field)) {
                case "bool" -> "in.bool(tag)";
                case "string" -> "in.string(tag)";
                case "int32", "uint32" -> "in.int32(tag)";
                case "int64", "uint64" -> "in.int64(tag)";
                case "double" -> "in.float64(tag)";
                default -> throw new IllegalStateException("no reader for " + field.type());
            };
        }

        if (!field.repeated()) {
            return target + " = " + value;
        }

        if (proto.messagesByName().containsKey(field.type())) {
            return target + " = add(" + target + ", " + value + ")";
        }

        if ("uint64".equals(field.type())) {
            return target + " = readUint64List(in, tag, " + target + ")";
        }

        throw new IllegalStateException("no reader for repeated " + field.type() + " (" + field.protoName() + ")");
    }

    private String readEnum(EnumType type) {
        String java = javaName(type.name());
        StringBuilder source = new StringBuilder();

        source.append("    private static ").append(java).append(" read").append(java).append("(int number) {\n");
        source.append("        return switch (number) {\n");

        for (EnumConstant constant : type.generated()) {
            source.append("            case ")
                .append(constant.number())
                .append(" -> ")
                .append(java)
                .append('.')
                .append(constant.name())
                .append(";\n");
        }

        source.append("            default -> throw new IllegalStateException(\"")
            .append(type.name())
            .append(" has no value \" + number);\n");
        source.append("        };\n");
        source.append("    }\n\n");

        return source.toString();
    }

    // --- the writer --------------------------------------------------

    private String encoder() {
        StringBuilder source = new StringBuilder(header());

        source.append("package ").append(INTERNAL_PACKAGE).append(";\n\n");
        source.append("import ").append(NODES_PACKAGE).append(".*;\n");
        source.append("import org.jspecify.annotations.Nullable;\n\n");
        source.append("""
            import java.nio.charset.StandardCharsets;
            import java.util.Arrays;
            import java.util.List;

            /**
             * The records in {@code %s}, written back as protobuf bytes exactly the way
             * libpg_query's upb encoder writes them: ascending field number, a field whose value is the
             * type's zero left out, and a message or a oneof alternative that is there written even when
             * it holds nothing.
             *
             * <p>This exists for one reason: a test re-encodes every answer native libpg_query gives and
             * compares the bytes, which shows that the records hold exactly what libpg_query wrote. It is
             * generated into the test sources only and is no part of the library.
             */
            public final class ProtobufEncoder {

                private ProtobufEncoder() {
                }

            """.formatted(NODES_PACKAGE));

        for (String root : ROOTS) {
            source.append("""
                    /** The bytes libpg_query would have written for {@code %2$s}. */
                    public static byte[] %1$s(%2$s %1$s) {
                        Writer out = new Writer();

                        write%2$s(out, %1$s);

                        return out.toByteArray();
                    }

                """.formatted(lowerFirst(root), root));
        }

        for (Message message : proto.messages()) {
            if (proto.reachable().contains(message.name())) {
                source.append(writeMessage(message));
            }
        }

        source.append(WRITER);

        return source.append("}\n").toString();
    }

    private String writeMessage(Message message) {
        String java = javaName(message.name());
        StringBuilder source = new StringBuilder();

        if (message.isNode()) {
            return writeOneof("Node", "writeNode", message.oneofs().get(0));
        }

        List<String> statements = new ArrayList<>();

        if (message.members().isEmpty()) {
            // The message holds no field, so upb writes it as an empty message and this
            // method writes nothing; the signature stays uniform with every other one.
            source.append("    @SuppressWarnings(\"UnusedVariable\")\n");
        }

        source.append("    private static void write").append(java).append("(Writer out, ").append(java)
            .append(" value) {\n");

        for (Member member : message.members().stream().sorted(Comparator.comparingInt(Member::number)).toList()) {
            if (member instanceof Oneof oneof) {
                statements.add(
                    "        write" + java + capitalize(oneof.name()) + "(out, value."
                        + component(oneof.name()) + "());\n"
                );
            } else {
                statements.add(write((Field) member));
            }
        }

        for (int i = 0; i < statements.size(); i++) {
            boolean block = statements.get(i).indexOf('\n') != statements.get(i).length() - 1;

            if (i > 0 && (block || statements.get(i - 1).indexOf('\n') != statements.get(i - 1).length() - 1)) {
                source.append('\n');
            }

            source.append(statements.get(i));
        }

        source.append("    }\n\n");

        for (Oneof oneof : message.oneofs()) {
            source.append(
                writeOneof(
                    java + "." + capitalize(oneof.name()), "write" + java + capitalize(oneof.name()),
                    oneof
                )
            );
        }

        return source.toString();
    }

    private String write(Field field) {
        String value = "value." + component(field.protoName()) + "()";

        if (field.repeated()) {
            if ("uint64".equals(field.type())) {
                return "        out.uint64List(" + field.number() + ", " + value + ");\n";
            }

            String element = javaName(field.type());
            StringBuilder source = new StringBuilder();

            source.append("        for (")
                .append("Node".equals(element) ? "@Nullable " : "")
                .append(element)
                .append(" item : ")
                .append(value)
                .append(") {\n");
            source.append("            int at = out.open(").append(field.number()).append(");\n\n");

            if ("Node".equals(element)) {
                source.append("            if (item != null) {\n");
                source.append("                writeNode(out, item);\n");
                source.append("            }\n\n");
            } else {
                source.append("            write").append(element).append("(out, item);\n");
            }

            source.append("            out.close(at);\n");
            source.append("        }\n");

            return source.toString();
        }

        if (proto.messagesByName().containsKey(field.type())) {
            String element = javaName(field.type());

            return "        if (" + value + " != null) {\n"
                + "            int at = out.open(" + field.number() + ");\n\n"
                + "            write" + element + "(out, " + value + ");\n"
                + "            out.close(at);\n"
                + "        }\n";
        }

        if (proto.enumsByName().containsKey(field.type())) {
            return "        out.enumNumber(" + field.number() + ", " + value + ".number());\n";
        }

        String method = switch (scalar(field)) {
            case "bool" -> "bool";
            case "string" -> "string";
            case "int32" -> "int32";
            case "uint32" -> "uint32";
            case "int64", "uint64" -> "int64";
            case "double" -> "float64";
            default -> throw new IllegalStateException("no writer for " + field.type());
        };

        return "        out." + method + "(" + field.number() + ", " + value + ");\n";
    }

    private String writeOneof(String type, String method, Oneof oneof) {
        StringBuilder source = new StringBuilder();

        // A nested interface is annotated on its own name: Owner.@Nullable Nested.
        int nested = type.lastIndexOf('.');
        String nullable = nested < 0
            ? "@Nullable " + type
            : type.substring(0, nested + 1) + "@Nullable " + type.substring(nested + 1);

        source.append("    private static void ").append(method).append("(Writer out, ").append(nullable)
            .append(" value) {\n");
        source.append("        if (value == null) {\n");
        source.append("            return;\n");
        source.append("        }\n");

        for (Field alternative : oneof.alternatives()) {
            String element = javaName(alternative.type());

            source.append('\n');
            source.append("        if (value instanceof ").append(element).append(" alternative) {\n");
            source.append("            int at = out.open(").append(alternative.number()).append(");\n\n");
            source.append("            write").append(element).append("(out, alternative);\n");
            source.append("            out.close(at);\n\n");
            source.append("            return;\n");
            source.append("        }\n");
        }

        source.append('\n');
        source.append("        throw new IllegalStateException(\"")
            .append(type)
            .append(" has no alternative \" + value.getClass());\n");
        source.append("    }\n\n");

        return source.toString();
    }

    // --- names and types ---------------------------------------------

    /**
     * The type a record component and the local the reader fills it from have, with the nullness
     * the tree states: a singular message is {@code @Nullable}, because it is a C {@code NULL}
     * pointer where PostgreSQL wrote none, and the element of a {@code repeated Node} is
     * {@code @Nullable}, because libpg_query writes an empty {@code Node} for a {@code NULL} in a
     * PostgreSQL list. A string, an enum, a list, and the element of any other repeated message
     * stay non-null.
     */
    private String componentType(Field field, Message message) {
        if (field.repeated()) {
            return "Node".equals(field.type()) ? "List<@Nullable Node>" : type(field, message);
        }

        return proto.messagesByName().containsKey(field.type())
            ? "@Nullable " + javaName(field.type())
            : type(field, message);
    }

    /**
     * The type of the local the reader fills one field in: the component's type, and
     * {@code @Nullable} for a repeated field as well, because the list is built on first use.
     */
    private String localType(Field field, Message message) {
        String type = componentType(field, message);

        return field.repeated() ? "@Nullable " + type : type;
    }

    private String type(Field field, Message message) {
        if (proto.messagesByName().containsKey(field.type()) || proto.enumsByName().containsKey(field.type())) {
            String java = javaName(field.type());

            return field.repeated() ? "List<" + java + ">" : java;
        }

        String scalar = SCALARS.get(scalar(field));

        if (field.repeated()) {
            return switch (scalar) {
                case "long" -> "List<Long>";
                default -> throw new IllegalStateException(
                    message.name() + "." + field.protoName() + " is a repeated " + field.type()
                        + ", which the generator does not read"
                );
            };
        }

        return scalar;
    }

    private String scalar(Field field) {
        String scalar = SCALARS.get(field.type());

        if (scalar == null) {
            throw new IllegalStateException("unknown field type " + field.type());
        }

        return field.type();
    }

    private String initial(Field field) {
        if (field.repeated()) {
            return "null";
        }

        if (proto.messagesByName().containsKey(field.type())) {
            return "null";
        }

        if (proto.enumsByName().containsKey(field.type())) {
            return javaName(field.type()) + "." + proto.enumsByName().get(field.type()).zero().name();
        }

        return switch (scalar(field)) {
            case "bool" -> "false";
            case "string" -> "\"\"";
            // Every number, a double among them, reads as 0 where libpg_query wrote
            // nothing.
            default -> "0";
        };
    }

    private static String javaName(String protoName) {
        String renamed = RENAMED.get(protoName);

        if (renamed != null) {
            return renamed;
        }

        if (protoName.equals("List") || javaLang(protoName)) {
            throw new IllegalStateException(protoName + " would shadow a Java type and has no name of its own here");
        }

        return protoName;
    }

    private static boolean javaLang(String name) {
        try {
            Class.forName("java.lang." + name);

            return true;
        } catch (ClassNotFoundException absent) {
            return false;
        }
    }

    /** A proto field name as a record component: {@code how_many} becomes {@code howMany}. */
    private static String component(String protoName) {
        String[] parts = protoName.split("_", -1);
        StringBuilder name = new StringBuilder(parts[0]);

        for (int i = 1; i < parts.length; i++) {
            name.append(capitalize(parts[i]));
        }

        if (JAVA_KEYWORDS.contains(name.toString())) {
            throw new IllegalStateException(protoName + " is a Java keyword and has no name of its own here");
        }

        return name.toString();
    }

    private static String lowerFirst(String name) {
        return name.isEmpty() ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    private static String capitalize(String name) {
        return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static String header() {
        return """
            // Generated from pg_query.proto by src/generator/java/org/sqlcj/pgparser/generator/NodeGenerator.java.
            // Do not edit, and do not commit: the build writes this file again from the proto every time.

            """;
    }

    /** One declaration, wrapped at the formatter's line width on its argument separators. */
    private static String wrap(String line) {
        if (line.length() <= LINE_WIDTH) {
            return line + "\n";
        }

        String indent = " ".repeat(line.indexOf(line.trim()) + 8);
        StringBuilder wrapped = new StringBuilder();
        StringBuilder current = new StringBuilder();

        for (String part : line.split("(?<=, )", -1)) {
            if (current.length() + part.length() > LINE_WIDTH && current.length() > 0) {
                wrapped.append(current.toString().stripTrailing()).append('\n');
                current = new StringBuilder(indent);
            }

            current.append(part);
        }

        return wrapped.append(current).append('\n').toString();
    }

    // --- pg_query.proto ----------------------------------------------

    /** One token, with the line it came from so that a failure can say where. */
    private record Word(String text, int line) {
    }

    private sealed interface Member permits Field, Oneof {

        /** The field number this member is written at, which is the lowest one a oneof holds. */
        int number();
    }

    private record Field(boolean repeated, String type, String protoName, int number) implements Member {
    }

    private record Oneof(String name, List<Field> alternatives) implements Member {

        @Override
        public int number() {
            return alternatives.get(0).number();
        }
    }

    private record Message(String name, List<Member> members) {

        boolean isNode() {
            return "Node".equals(name);
        }

        /** Every field, a oneof's alternatives among them, in the file's order. */
        List<Field> fields() {
            List<Field> fields = new ArrayList<>();

            for (Member member : members) {
                if (member instanceof Oneof oneof) {
                    fields.addAll(oneof.alternatives());
                } else {
                    fields.add((Field) member);
                }
            }

            return fields;
        }

        List<Oneof> oneofs() {
            List<Oneof> oneofs = new ArrayList<>();

            for (Member member : members) {
                if (member instanceof Oneof oneof) {
                    oneofs.add(oneof);
                }
            }

            return oneofs;
        }

        Oneof oneofOf(Field field) {
            for (Oneof oneof : oneofs()) {
                if (oneof.alternatives().contains(field)) {
                    return oneof;
                }
            }

            return null;
        }
    }

    private record EnumConstant(String name, int number, boolean declared) {

        EnumConstant(String name, int number) {
            this(name, number, true);
        }
    }

    private record EnumType(String name, List<EnumConstant> constants) {

        EnumConstant zero() {
            for (EnumConstant constant : constants) {
                if (constant.number() == 0) {
                    return constant;
                }
            }

            throw new IllegalStateException("enum " + name + " has no constant numbered 0");
        }

        /**
         * Whether this is PostgreSQL's set of scanner tokens, which is the one enum in
         * {@code pg_query.proto} that is not closed: it names a token after the character it is,
         * {@code ASCII_91} for {@code [}, and PostgreSQL's scanner answers with any character it
         * does not otherwise match.
         */
        boolean isCharacterTokens() {
            for (EnumConstant constant : constants) {
                if (constant.name().equals("ASCII_" + constant.number())) {
                    return true;
                }
            }

            return false;
        }

        /** The constants the generated enum holds, in the file's order. */
        List<EnumConstant> generated() {
            return isCharacterTokens() ? withEveryCharacter() : constants;
        }

        /**
         * The same constants, followed by one per character code the file leaves out, so that the
         * enum holds every token PostgreSQL's scanner can answer with. {@code pg_query.proto} names
         * only the characters PostgreSQL's grammar uses, and proto3 enums are open, so libpg_query
         * writes 123 for the opening brace that its own regression SQL holds.
         */
        List<EnumConstant> withEveryCharacter() {
            List<EnumConstant> every = new ArrayList<>(constants);
            Set<Integer> declared = new LinkedHashSet<>();

            for (EnumConstant constant : constants) {
                declared.add(constant.number());
            }

            for (int character = 1; character <= 255; character++) {
                if (!declared.contains(character)) {
                    every.add(new EnumConstant("ASCII_" + character, character, false));
                }
            }

            return every;
        }
    }

    /** {@code pg_query.proto}, read into the messages and enums it declares, in its own order. */
    private static final class Proto {

        private final Map<String, Message> messages = new LinkedHashMap<>();

        private final Map<String, EnumType> enums = new LinkedHashMap<>();

        private final Set<String> reachable = new LinkedHashSet<>();

        private final Set<String> usedEnums = new LinkedHashSet<>();

        private final Set<String> nodeAlternatives = new LinkedHashSet<>();

        private final Map<String, String> oneofAlternatives = new LinkedHashMap<>();

        private final List<Word> words;

        private int at;

        private Proto(List<Word> words) {
            this.words = words;
        }

        static Proto read(Path file) {
            String text;

            try {
                text = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }

            Proto proto = new Proto(words(text));

            proto.parse();
            proto.resolve();

            return proto;
        }

        List<Message> messages() {
            return List.copyOf(messages.values());
        }

        List<EnumType> enums() {
            return List.copyOf(enums.values());
        }

        Map<String, Message> messagesByName() {
            return messages;
        }

        Map<String, EnumType> enumsByName() {
            return enums;
        }

        Set<String> reachable() {
            return reachable;
        }

        Set<String> usedEnums() {
            return usedEnums;
        }

        Set<String> nodeAlternatives() {
            return nodeAlternatives;
        }

        /** Each message that is a {@code oneof} alternative, as the nested interface it implements. */
        Map<String, String> oneofAlternatives() {
            return oneofAlternatives;
        }

        Message node() {
            return messages.get("Node");
        }

        // --- the file ------------------------------------------------

        private void parse() {
            expect("syntax");
            expect("=");
            expectString("proto3");
            expect(";");
            expect("package");
            expect("pg_query");
            expect(";");

            while (at < words.size()) {
                String word = next();

                switch (word) {
                    case "message" -> message();
                    case "enum" -> enumeration();
                    default -> throw fail("expected message or enum, not " + word);
                }
            }
        }

        private void message() {
            String name = next();

            expect("{");

            if (SKIPPED.equals(name)) {
                skipBody();

                return;
            }

            List<Member> members = new ArrayList<>();

            while (!"}".equals(peek())) {
                if ("oneof".equals(peek())) {
                    members.add(oneof());
                } else {
                    members.add(field());
                }
            }

            expect("}");

            if (messages.put(name, new Message(name, members)) != null) {
                throw fail("message " + name + " is declared twice");
            }
        }

        private Oneof oneof() {
            expect("oneof");

            String name = next();

            expect("{");

            List<Field> alternatives = new ArrayList<>();

            while (!"}".equals(peek())) {
                alternatives.add(field());
            }

            expect("}");

            if (alternatives.isEmpty()) {
                throw fail("oneof " + name + " holds nothing");
            }

            return new Oneof(name, alternatives);
        }

        private Field field() {
            String word = next();
            boolean repeated = "repeated".equals(word);
            String type = repeated ? next() : word;

            if (!type.matches("[A-Za-z_][A-Za-z_0-9]*")) {
                throw fail("expected a field type, not " + type);
            }

            String name = next();

            expect("=");

            int number = number();

            if ("[".equals(peek())) {
                expect("[");
                expect("json_name");
                expect("=");
                string();
                expect("]");
            }

            expect(";");

            return new Field(repeated, type, name, number);
        }

        private void enumeration() {
            String name = next();

            expect("{");

            List<EnumConstant> constants = new ArrayList<>();

            while (!"}".equals(peek())) {
                String constant = next();

                expect("=");

                constants.add(new EnumConstant(constant, number()));

                expect(";");
            }

            expect("}");

            if (enums.put(name, new EnumType(name, constants)) != null) {
                throw fail("enum " + name + " is declared twice");
            }

            enums.get(name).zero();
        }

        /** Skips a declaration the generator does not read, by matching its braces. */
        private void skipBody() {
            int depth = 1;

            while (depth > 0) {
                String word = next();

                if ("{".equals(word)) {
                    depth++;
                } else if ("}".equals(word)) {
                    depth--;
                }
            }
        }

        // --- what the generated sources need -------------------------

        private void resolve() {
            for (String root : ROOTS) {
                if (!messages.containsKey(root)) {
                    throw new IllegalStateException("pg_query.proto declares no " + root);
                }
            }

            Message node = node();

            if (node == null || node.oneofs().size() != 1 || !node.members().equals(node.oneofs())) {
                throw new IllegalStateException("Node is not one oneof of messages");
            }

            for (String root : ROOTS) {
                walk(root);
            }

            for (Message message : messages.values()) {
                if (!reachable.contains(message.name())) {
                    continue;
                }

                for (Oneof oneof : message.oneofs()) {
                    for (Field alternative : oneof.alternatives()) {
                        if (message.isNode()) {
                            nodeAlternatives.add(alternative.type());
                        } else {
                            oneofAlternatives.put(
                                alternative.type(),
                                javaName(message.name()) + "." + capitalize(oneof.name())
                            );
                        }
                    }
                }
            }
        }

        private void walk(String name) {
            if (!reachable.add(name)) {
                return;
            }

            for (Field field : messages.get(name).fields()) {
                if (messages.containsKey(field.type())) {
                    walk(field.type());
                } else if (enums.containsKey(field.type())) {
                    usedEnums.add(field.type());
                } else if (!SCALARS.containsKey(field.type())) {
                    throw new IllegalStateException(
                        name + "." + field.protoName() + " is a " + field.type()
                            + ", which pg_query.proto does not declare"
                    );
                }
            }
        }

        // --- words ---------------------------------------------------

        private String next() {
            if (at == words.size()) {
                throw new IllegalStateException("pg_query.proto ends in the middle of a declaration");
            }

            return words.get(at++).text();
        }

        private String peek() {
            if (at == words.size()) {
                throw new IllegalStateException("pg_query.proto ends in the middle of a declaration");
            }

            return words.get(at).text();
        }

        private void expect(String word) {
            String read = next();

            if (!read.equals(word)) {
                at--;

                throw fail("expected " + word + ", not " + read);
            }
        }

        private String string() {
            String word = next();

            if (word.length() < 2 || !word.startsWith("\"") || !word.endsWith("\"")) {
                at--;

                throw fail("expected a string, not " + word);
            }

            return word.substring(1, word.length() - 1);
        }

        private void expectString(String value) {
            String read = string();

            if (!read.equals(value)) {
                throw fail("expected \"" + value + "\", not \"" + read + "\"");
            }
        }

        private int number() {
            String word = next();

            try {
                return Integer.parseInt(word);
            } catch (NumberFormatException e) {
                at--;

                throw fail("expected a field number, not " + word);
            }
        }

        private IllegalStateException fail(String what) {
            int line = at < words.size() ? words.get(at).line() : words.get(words.size() - 1).line();

            return new IllegalStateException("pg_query.proto line " + line + ": " + what);
        }

        /**
         * The file as words: a name, a number, a quoted string, or one of {@code { } = ; [ ] ,}.
         * Both comment forms are dropped.
         */
        private static List<Word> words(String text) {
            List<Word> words = new ArrayList<>();
            int line = 1;
            int at = 0;

            while (at < text.length()) {
                char c = text.charAt(at);

                if (c == '\n') {
                    line++;
                    at++;
                } else if (Character.isWhitespace(c)) {
                    at++;
                } else if (text.startsWith("//", at)) {
                    while (at < text.length() && text.charAt(at) != '\n') {
                        at++;
                    }
                } else if (text.startsWith("/*", at)) {
                    int end = text.indexOf("*/", at + 2);

                    if (end < 0) {
                        throw new IllegalStateException("pg_query.proto line " + line + ": a comment never ends");
                    }

                    for (int i = at; i < end; i++) {
                        if (text.charAt(i) == '\n') {
                            line++;
                        }
                    }

                    at = end + 2;
                } else if (c == '"') {
                    int end = text.indexOf('"', at + 1);

                    if (end < 0) {
                        throw new IllegalStateException("pg_query.proto line " + line + ": a string never ends");
                    }

                    words.add(new Word(text.substring(at, end + 1), line));
                    at = end + 1;
                } else if (Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-') {
                    int end = at;

                    while (
                        end < text.length()
                            && (Character.isLetterOrDigit(text.charAt(end))
                                || text.charAt(end) == '_'
                                || text.charAt(end) == '.'
                                || text.charAt(end) == '-')
                    ) {
                        end++;
                    }

                    words.add(new Word(text.substring(at, end), line));
                    at = end;
                } else if ("{}=;[],<>".indexOf(c) >= 0) {
                    words.add(new Word(String.valueOf(c), line));
                    at++;
                } else {
                    throw new IllegalStateException("pg_query.proto line " + line + ": " + c + " means nothing here");
                }
            }

            return words;
        }
    }

    // --- the hand-written parts of the generated sources -------------

    private static final String READER = """
            /**
             * The protobuf wire format, read strictly. Every position is an absolute offset into the
             * message, and every message is read up to the end its own length gave.
             */
            private static final class Reader {

                private final byte[] bytes;

                private int position;

                Reader(byte[] bytes) {
                    this.bytes = bytes;
                }

                /** Whether another field starts before {@code end}, which no field may run past. */
                boolean before(int end) {
                    if (position > end) {
                        throw malformed("a field ran past the end of its message");
                    }

                    return position < end;
                }

                int tag() {
                    long tag = varint();

                    if (tag < 8 || tag > Integer.MAX_VALUE) {
                        throw malformed(tag + " is not a field tag");
                    }

                    return (int) tag;
                }

                int wireType(int tag) {
                    return tag & 7;
                }

                boolean bool(int tag) {
                    expect(tag, 0);

                    return varint() != 0;
                }

                int int32(int tag) {
                    expect(tag, 0);

                    return (int) varint();
                }

                long int64(int tag) {
                    expect(tag, 0);

                    return varint();
                }

                int enumNumber(int tag) {
                    expect(tag, 0);

                    return (int) varint();
                }

                double float64(int tag) {
                    expect(tag, 1);

                    return Double.longBitsToDouble(fixed64());
                }

                String string(int tag) {
                    int end = limit(tag);
                    String value = new String(bytes, position, end - position, StandardCharsets.UTF_8);

                    position = end;

                    return value;
                }

                /** The end of a length-delimited field, with the position left on its first byte. */
                int limit(int tag) {
                    expect(tag, 2);

                    long length = varint();

                    if (length < 0 || length > bytes.length - position) {
                        throw malformed(length + " bytes of field " + (tag >>> 3) + " do not fit");
                    }

                    return position + (int) length;
                }

                long varint() {
                    long value = 0;

                    for (int shift = 0; shift < 64; shift += 7) {
                        if (position == bytes.length) {
                            throw malformed("the input ends inside a varint");
                        }

                        byte read = bytes[position++];
                        value |= (long) (read & 0x7f) << shift;

                        if (read >= 0) {
                            return value;
                        }
                    }

                    throw malformed("a varint is longer than ten bytes");
                }

                IllegalStateException unknownField(int tag, String message) {
                    return malformed(message + " has no field " + (tag >>> 3));
                }

                private long fixed64() {
                    if (bytes.length - position < 8) {
                        throw malformed("the input ends inside a 64-bit field");
                    }

                    long value = 0;

                    for (int i = 0; i < 8; i++) {
                        value |= (long) (bytes[position + i] & 0xff) << (8 * i);
                    }

                    position += 8;

                    return value;
                }

                private void expect(int tag, int wireType) {
                    if (wireType(tag) != wireType) {
                        throw malformed("field " + (tag >>> 3) + " is wire type " + wireType(tag) + ", not "
                            + wireType);
                    }
                }

                private IllegalStateException malformed(String what) {
                    return new IllegalStateException("malformed protobuf at byte " + position + ": " + what);
                }
            }
        """;

    private static final String WRITER = """
            /**
             * The protobuf wire format, written as upb writes it. A length-delimited field is opened with
             * one byte reserved for its length and closed once its body is there, which moves the body
             * only when the length needs more than one byte.
             */
            private static final class Writer {

                private byte[] bytes = new byte[1024];

                private int size;

                void bool(int field, boolean value) {
                    if (value) {
                        tag(field, 0);
                        varint(1);
                    }
                }

                void int32(int field, int value) {
                    if (value != 0) {
                        tag(field, 0);
                        varint(value);
                    }
                }

                void uint32(int field, int value) {
                    if (value != 0) {
                        tag(field, 0);
                        varint(Integer.toUnsignedLong(value));
                    }
                }

                void int64(int field, long value) {
                    if (value != 0) {
                        tag(field, 0);
                        varint(value);
                    }
                }

                /** A double is left out only when every bit of it is 0, so that -0.0 is written. */
                void float64(int field, double value) {
                    long bits = Double.doubleToRawLongBits(value);

                    if (bits != 0) {
                        tag(field, 1);
                        fixed64(bits);
                    }
                }

                void string(int field, String value) {
                    if (!value.isEmpty()) {
                        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);

                        tag(field, 2);
                        varint(utf8.length);
                        ensure(utf8.length);
                        System.arraycopy(utf8, 0, bytes, size, utf8.length);
                        size += utf8.length;
                    }
                }

                void enumNumber(int field, int number) {
                    if (number != 0) {
                        tag(field, 0);
                        varint(number);
                    }
                }

                /** A repeated uint64, packed, as upb writes a bitmapset. */
                void uint64List(int field, List<Long> values) {
                    if (values.isEmpty()) {
                        return;
                    }

                    int at = open(field);

                    for (long value : values) {
                        varint(value);
                    }

                    close(at);
                }

                /** Writes the tag of a length-delimited field and reserves one byte for its length. */
                int open(int field) {
                    tag(field, 2);
                    ensure(1);
                    bytes[size++] = 0;

                    return size - 1;
                }

                /** Writes the length of the field opened at {@code at}, moving its body if it has to. */
                void close(int at) {
                    int length = size - at - 1;
                    int width = width(length);

                    if (width > 1) {
                        ensure(width - 1);
                        System.arraycopy(bytes, at + 1, bytes, at + width, length);
                        size += width - 1;
                    }

                    int position = at;
                    long value = length;

                    while ((value & ~0x7fL) != 0) {
                        bytes[position++] = (byte) ((value & 0x7f) | 0x80);
                        value >>>= 7;
                    }

                    bytes[position] = (byte) value;
                }

                byte[] toByteArray() {
                    return Arrays.copyOf(bytes, size);
                }

                private void tag(int field, int wireType) {
                    varint((long) field << 3 | wireType);
                }

                /** A negative value is sign-extended to 64 bits, which is ten bytes, as protobuf asks. */
                private void varint(long value) {
                    long rest = value;

                    ensure(10);

                    while ((rest & ~0x7fL) != 0) {
                        bytes[size++] = (byte) ((rest & 0x7f) | 0x80);
                        rest >>>= 7;
                    }

                    bytes[size++] = (byte) rest;
                }

                private void fixed64(long value) {
                    ensure(8);

                    for (int i = 0; i < 8; i++) {
                        bytes[size++] = (byte) (value >>> (8 * i));
                    }
                }

                private void ensure(int more) {
                    if (size + more > bytes.length) {
                        bytes = Arrays.copyOf(bytes, Math.max(size + more, bytes.length * 2));
                    }
                }

                private static int width(int length) {
                    int width = 1;

                    for (int rest = length; (rest >>>= 7) != 0; ) {
                        width++;
                    }

                    return width;
                }
            }
        """;
}
