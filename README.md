# pg-parser

PostgreSQL's own SQL parser for Java, with no native code and no server.

`pg-parser` reads SQL with PostgreSQL 18's grammar and answers with PostgreSQL's
own parse tree, its statement boundaries, or its tokens. It is
[libpg_query](https://github.com/pganalyze/libpg_query) 18.1.0 — PostgreSQL's
parser, extracted and kept buildable on its own — compiled to WebAssembly and
run inside the JVM by [Chicory](https://github.com/dylibso/chicory). There is no
JNI library, no process to start, and no database to connect to.

> This project is not made, maintained, or endorsed by pganalyze or by the
> PostgreSQL Global Development Group. It builds on libpg_query, which pganalyze
> maintains, and on PostgreSQL's own sources; both are credited in `NOTICE`.

## Coordinates

```xml
<dependency>
    <groupId>org.sqlcj</groupId>
    <artifactId>pg-parser</artifactId>
    <version>18.1.0</version>
</dependency>
```

```kotlin
implementation("org.sqlcj:pg-parser:18.1.0")
```

Java 17 or later. [Chicory](https://github.com/dylibso/chicory) is the only
dependency it brings, and it brings no native library of its own.

## Usage

One `PgParser` owns one parser and the thread it runs on, so it is built once
and used for as long as SQL has to be read:

```java
import org.sqlcj.pgparser.PgParser;
import org.sqlcj.pgparser.nodes.*;

try (PgParser parser = new PgParser()) {
    ParseResult result = parser.parse("SELECT id, name FROM users WHERE id = $1");

    SelectStmt select = (SelectStmt) result.stmts().get(0).stmt();
    RangeVar from = (RangeVar) select.fromClause().get(0);

    System.out.println(from.relname());                 // users
}
```

The tree is PostgreSQL's: one record per node, named as
[`pg_query.proto`](src/main/proto/pg_query.proto) names it, with `Node` as a
sealed interface over all 271 kinds of node. The build generates it, so every
field PostgreSQL writes is there and nothing is invented. `package-info` in
`org.sqlcj.pgparser.nodes` says what a `null`, an empty list, an enum, and an
unsigned field mean.

Three answers:

```java
try (PgParser parser = new PgParser()) {
    // The tree, for one statement or many.
    ParseResult tree = parser.parse("SELECT 1; SELECT 2");

    // Where each statement is, found by the scanner alone, so that a statement
    // the parser rejects is still located.
    for (StatementLocation statement : parser.split("SELECT 1; SELECT 2")) {
        System.out.println(statement.location() + "+" + statement.length());
    }

    // The tokens, keywords among them.
    for (ScanToken token : parser.scan("SELECT 1").tokens()) {
        System.out.println(token.token() + " " + token.keywordKind());
    }
}
```

SQL PostgreSQL rejects is a `PgParserException` carrying PostgreSQL's own
message and cursor position, neither changed nor added to:

```java
try {
    parser.parse("SELECT FROM");
} catch (PgParserException e) {
    e.getMessage();        // syntax error at end of input
    e.cursorPosition();    // 12
}
```

## Positions

Every location in a tree, every `start` and `end` of a token, and every
`StatementLocation` is a **byte offset into the SQL as UTF-8**, which is how
PostgreSQL counts. A location of `-1` means PostgreSQL recorded none.

`PgParserException.cursorPosition()` is the one exception: it is PostgreSQL's
own `cursorpos`, which **counts characters — Unicode code points — from 1**. For
`SELECT 'ä', FROM x` it is 13, the thirteenth character, because the two-byte `ä`
counts once; the zero-based byte offset of `FROM` in the same SQL is 13 too, and
its one-based byte count is 14. A Java `String` counts a code point above
`U+FFFF` as two `char`s, so `codePointCount` rather than `length` compares with
this position.

## Threads and closing

The parser is single-threaded, as PostgreSQL's is. Calls on one `PgParser` are
serialized; a program that reads SQL on several threads at once gives each
thread its own parser.

The calling thread needs no stack of its own and no `-Xss`: reading the SQL and
building the tree both happen on the parser's own thread, which is created with
the stack PostgreSQL's grammar and libpg_query's own depth limits need.

`close()` stops that thread and releases the parser's memory. There is no shared
instance and no static state, so a class loader that is finished with this
library can be collected.

## Versioning

The version names the libpg_query release, and so the PostgreSQL grammar, the
library reads SQL with: `18.1.0` is libpg_query 18.1.0. A fix of this library's
own on the same grammar adds a fourth number, `18.1.0.1`, which Maven and Gradle
order between `18.1.0` and `18.1.1`.

## Licenses

This library's own code is Apache-2.0 (`LICENSE`). The jar carries the compiled
module and classes generated from `pg_query.proto`, so it redistributes
third-party code: libpg_query and upb under BSD-3-Clause, PostgreSQL's sources
under the PostgreSQL License, and parts of wasi-libc and LLVM. `NOTICE` names
every part with its share of the module, and `licenses/` holds the full texts;
the jar carries both under `META-INF`.

## Building

A JDK is all the build needs: 17.0.19 or later, or 21.0.8 or later, because the
build runs NullAway in JSpecify mode and older JDKs of either line cannot. It
compiles the committed WebAssembly module with Chicory's Maven plugin and
generates the parse tree from the committed `pg_query.proto`, so there is no C
compiler, no wasi-sdk, and no protobuf tool in the way:

```sh
./mvnw verify
```

Rebuilding the module itself needs wasi-sdk 34.0, which the script downloads,
and a POSIX shell. It also installs `pg_query.proto` from the same pinned
archive. The build is reproducible, and `--check` says so without touching the
committed files:

```sh
module/build.sh            # install src/main/wasm/pg_query.wasm and src/main/proto/pg_query.proto
module/build.sh --check    # rebuild and compare both with the committed ones
```

Agreement with native libpg_query is checked against libpg_query itself. The
`reference` profile builds a native reference program from the unpatched archive
with libpg_query's own Makefile — the only part of the build that needs a C
compiler — and compares every answer with it, over libpg_query's regression SQL
and over any file of statements named with `-Dpgparser.reference.statements`:

```sh
./mvnw verify -Preference
```
