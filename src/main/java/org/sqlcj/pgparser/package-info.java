/**
 * PostgreSQL's own SQL parser for Java: {@link org.sqlcj.pgparser.PgParser} reads SQL with
 * PostgreSQL 18's grammar, through libpg_query 18.1.0 compiled to WebAssembly, and answers with
 * PostgreSQL's parse tree in {@link org.sqlcj.pgparser.nodes}.
 *
 * <p>This package is the whole API: a parser, the statement boundaries it can find without parsing,
 * the failure PostgreSQL reports, and the tree package it answers with. Everything under
 * {@code org.sqlcj.pgparser.internal} is this library's own and may change in any release.
 *
 * <p>There is no native code and no server: the parser runs inside the JVM, needs no database, and
 * reads nothing but the SQL it is given.
 */
@NullMarked
package org.sqlcj.pgparser;

import org.jspecify.annotations.NullMarked;
