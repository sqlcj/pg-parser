package org.sqlcj.pgparser.internal;

import org.junit.jupiter.api.Test;
import org.sqlcj.pgparser.PgParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.module.Configuration;
import java.lang.module.ModuleFinder;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The built jar and Chicory, loaded through two class loaders in one JVM, as a Gradle daemon or a
 * Maven reactor loads plugins. Each loader's parent is the platform loader, so each loads its own
 * copy of every class, including the classes the module was compiled into.
 */
class ClassLoaderIT {

    @Test
    void parsesFromTwoClassLoadersInOneJvm() throws ReflectiveOperationException {
        URL[] jars = jars();

        try (
            URLClassLoader first = new URLClassLoader("first", jars, platformLoader());
            URLClassLoader second = new URLClassLoader("second", jars, platformLoader())
        ) {
            Class<?> firstClass = first.loadClass(PgParser.class.getName());
            Class<?> secondClass = second.loadClass(PgParser.class.getName());

            assertNotSame(firstClass, secondClass, "both loaders answered with the same class");
            assertNotSame(firstClass.getClassLoader(), secondClass.getClassLoader());

            // Each loader holds its own copy of every node class, so the two trees are not
            // the same type and cannot be compared with equals; their printed form is.
            String tree = parse(firstClass);

            assertTrue(tree.startsWith("ParseResult[version="), "not a tree but " + tree);
            assertTrue(tree.contains("relname=users"), "not the tree of that SQL but " + tree);
            assertEquals(tree, parse(secondClass));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The same jars on the module path instead: the module descriptor resolves against Chicory's
     * own named modules in a layer of its own, and the parser answers the same way through it.
     */
    @Test
    void parsesFromAModuleLayerOfItsOwn() throws ReflectiveOperationException {
        ModuleFinder finder = ModuleFinder.of(paths().toArray(Path[]::new));
        Configuration configuration = ModuleLayer.boot()
            .configuration()
            .resolve(finder, ModuleFinder.of(), Set.of("org.sqlcj.pgparser"));
        ModuleLayer layer = ModuleLayer.defineModulesWithOneLoader(
            configuration,
            List.of(ModuleLayer.boot()),
            platformLoader()
        ).layer();
        Module module = layer.findModule("org.sqlcj.pgparser").orElseThrow();

        assertTrue(module.isNamed(), "the jar did not resolve as a named module");

        String tree = parse(module.getClassLoader().loadClass(PgParser.class.getName()));

        assertTrue(tree.startsWith("ParseResult[version="), "not a tree but " + tree);
        assertTrue(tree.contains("relname=users"), "not the tree of that SQL but " + tree);
    }

    private static String parse(Class<?> pgParser) throws ReflectiveOperationException {
        Object instance = pgParser.getConstructor().newInstance();

        try {
            return pgParser.getMethod("parse", String.class)
                .invoke(instance, "SELECT id, name FROM users WHERE id = $1")
                .toString();
        } finally {
            pgParser.getMethod("close").invoke(instance);
        }
    }

    /** The platform loader sees no application class path, so each loader loads its own copy. */
    private static ClassLoader platformLoader() {
        return ClassLoader.getPlatformClassLoader();
    }

    private static URL[] jars() {
        return paths().stream().map(ClassLoaderIT::url).toArray(URL[]::new);
    }

    /** The built jar and every jar it needs at run time. */
    private static List<Path> paths() {
        List<Path> paths = new ArrayList<>();

        paths.add(Path.of(System.getProperty("pgparser.jar")));

        try (Stream<Path> entries = Files.list(Path.of(System.getProperty("pgparser.runtimeJars")))) {
            entries.filter(path -> path.toString().endsWith(".jar")).sorted().forEach(paths::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        assertTrue(paths.size() > 1, "the run-time jars were not copied");

        return paths;
    }

    private static URL url(Path path) {
        try {
            return path.toUri().toURL();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
