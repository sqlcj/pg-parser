/**
 * PostgreSQL's own SQL parser for Java, as libpg_query compiled to WebAssembly and run by Chicory.
 *
 * <p>Two packages are exported: {@link org.sqlcj.pgparser}, the parser and what it answers with, and
 * {@link org.sqlcj.pgparser.nodes}, PostgreSQL's own parse tree. Everything else is this library's
 * own.
 */
module org.sqlcj.pgparser {

    requires com.dylibso.chicory.wasi;

    requires transitive static org.jspecify;

    exports org.sqlcj.pgparser;

    exports org.sqlcj.pgparser.nodes;
}
