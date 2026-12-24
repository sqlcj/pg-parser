# Contributing to pg-parser

Bug reports, ideas, and pull requests are welcome.

## Report SQL that is parsed wrongly

First run the statement on PostgreSQL 18. If PostgreSQL rejects it too, pg-parser is
right. If the two differ, open an issue with:

- the smallest statement that shows it;
- what pg-parser returns, and what you expect;
- the versions of pg-parser and Java.

The grammar is not written here. It comes from
[libpg_query](https://github.com/pganalyze/libpg_query), so a difference that
libpg_query has as well is fixed there.

## Build and test

You need a JDK: 17.0.19 or later, or 21.0.8 or later. On Windows, use `mvnw.cmd`.

```sh
./mvnw verify                       # build and run the tests
./mvnw test -Dtest=PgParserTest     # run one test class
./mvnw spotless:apply               # format the Java sources
```

The build stops if a source is not formatted, or if NullAway finds a possible `null`.

[Building](README.md#building) in the README explains the comparison with native
libpg_query, and how the WebAssembly module is built.

## Make a change

- Keep a pull request to one change, and add a test for new behavior.
- Do not edit generated or built files. The records of the tree come from
  `pg_query.proto` through `src/generator/java`, and `src/main/wasm/pg_query.wasm`
  comes from `module/build.sh`.
- Do not change or reword PostgreSQL's error messages and positions.
- A new runtime dependency needs a strong reason. Chicory is the only one.

## Security

Do not report a vulnerability in a public issue. The
[security policy](.github/SECURITY.md) says how to report it privately.
