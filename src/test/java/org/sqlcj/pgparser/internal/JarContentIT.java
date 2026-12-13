package org.sqlcj.pgparser.internal;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the built jar holds: no native code, the notices it redistributes the module under, and the
 * tree generated from {@code pg_query.proto}.
 */
class JarContentIT {

    private static final List<String> NATIVE_SUFFIXES = List.of(".so", ".dll", ".dylib", ".jnilib");

    @Test
    void noJarHoldsANativeLibrary() throws IOException {
        List<Path> jars = jars();

        assertTrue(jars.size() > 1, "the run-time jars were not copied");

        List<String> found = new ArrayList<>();

        for (Path jar : jars) {
            try (JarFile file = new JarFile(jar.toFile())) {
                file.stream()
                    .map(JarEntry::getName)
                    .filter(name -> NATIVE_SUFFIXES.stream().anyMatch(name::endsWith))
                    .forEach(name -> found.add(jar.getFileName() + "!" + name));
            }
        }

        assertEquals(List.of(), found);
    }

    /**
     * The jar is a named module of its own: its descriptor names it and exports exactly the two
     * packages that are API, so {@code internal} is reachable only on the class path. No
     * {@code Automatic-Module-Name} is left in the manifest, which would name every package.
     */
    @Test
    void theJarIsANamedModuleExportingOnlyTheApi() throws IOException {
        ModuleReference reference = ModuleFinder.of(Path.of(System.getProperty("pgparser.jar")))
            .findAll()
            .stream()
            .findFirst()
            .orElseThrow(() -> new AssertionError("the jar holds no module"));
        ModuleDescriptor descriptor = reference.descriptor();

        assertFalse(descriptor.isAutomatic(), "the jar carries no module descriptor");
        assertEquals("org.sqlcj.pgparser", descriptor.name());
        assertEquals(
            List.of("org.sqlcj.pgparser", "org.sqlcj.pgparser.nodes"),
            descriptor.exports().stream().map(ModuleDescriptor.Exports::source).sorted().toList(),
            "the module exports more or less than the API"
        );

        try (JarFile jar = new JarFile(Path.of(System.getProperty("pgparser.jar")).toFile())) {
            assertNull(
                jar.getManifest().getMainAttributes().getValue("Automatic-Module-Name"),
                "the manifest still names an automatic module"
            );
        }
    }

    /** The jar redistributes the compiled module, so it carries the notices with it. */
    @Test
    void theJarCarriesItsLicensesAndNotices() throws IOException {
        List<String> entries = entries();

        assertTrue(entries.contains("META-INF/LICENSE"), "no META-INF/LICENSE");
        assertTrue(entries.contains("META-INF/NOTICE"), "no META-INF/NOTICE");
        assertEquals(
            licenseTexts(),
            entries.stream()
                .filter(name -> name.startsWith("META-INF/licenses/") && !name.endsWith("/"))
                .sorted()
                .toList(),
            "the jar does not carry exactly the license texts in the licenses directory"
        );
        assertTrue(
            entries.contains("META-INF/licenses/libpg_query-BSD-3-Clause.txt"),
            "no libpg_query license text"
        );
        assertTrue(
            entries.contains("META-INF/licenses/PostgreSQL-License.txt"),
            "no PostgreSQL license text"
        );
    }

    /** The tree the library answers with, generated from pg_query.proto, is in the jar. */
    @Test
    void theJarCarriesTheGeneratedNodes() throws IOException {
        List<String> entries = entries();

        for (
            String name : List.of(
                "org/sqlcj/pgparser/PgParser.class",
                "org/sqlcj/pgparser/nodes/Node.class",
                "org/sqlcj/pgparser/nodes/package-info.class",
                "org/sqlcj/pgparser/nodes/SelectStmt.class",
                "org/sqlcj/pgparser/nodes/RangeVar.class",
                "org/sqlcj/pgparser/nodes/A_Const$Val.class",
                "org/sqlcj/pgparser/nodes/IntegerValue.class",
                "org/sqlcj/pgparser/nodes/Token.class",
                "org/sqlcj/pgparser/internal/ProtobufDecoder.class"
            )
        ) {
            assertTrue(entries.contains(name), "the jar holds no " + name);
        }

        // 275 messages reachable from ParseResult and ScanResult, Node among them, 73
        // enums, the package documentation, and A_Const's nested value interface.
        assertEquals(
            350,
            entries.stream()
                .filter(name -> name.startsWith("org/sqlcj/pgparser/nodes/") && !name.endsWith("/"))
                .count(),
            "the node package does not hold what pg_query.proto 18.1.0 declares"
        );
        assertTrue(
            entries.stream().noneMatch(name -> name.endsWith("ProtobufEncoder.class")),
            "the writer is a test source and belongs in no jar"
        );
    }

    private static List<String> entries() throws IOException {
        try (JarFile jar = new JarFile(Path.of(System.getProperty("pgparser.jar")).toFile())) {
            return jar.stream().map(JarEntry::getName).toList();
        }
    }

    private static List<String> licenseTexts() throws IOException {
        try (Stream<Path> texts = Files.list(Path.of("licenses"))) {
            return texts.map(path -> "META-INF/licenses/" + path.getFileName()).sorted().toList();
        }
    }

    private static List<Path> jars() throws IOException {
        List<Path> jars = new ArrayList<>();

        jars.add(Path.of(System.getProperty("pgparser.jar")));

        try (Stream<Path> entries = Files.list(Path.of(System.getProperty("pgparser.runtimeJars")))) {
            entries.filter(path -> path.toString().endsWith(".jar")).sorted().forEach(jars::add);
        }

        return jars;
    }
}
