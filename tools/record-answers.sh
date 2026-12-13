#!/bin/sh
#
# Records the native answers the default build's depth and FETCH tests compare
# against, into src/test/resources/org/sqlcj/pgparser/internal.
#
# This is a maintenance tool, not part of any build: the files it writes are
# committed, and the default build reads them without a C compiler. Run it
# again only when the pinned libpg_query release changes.

set -e

tools_dir=$(cd "$(dirname "$0")" && pwd)
project_dir=$(cd "$tools_dir/.." && pwd)
reference=$project_dir/target/reference
resources=$project_dir/src/test/resources/org/sqlcj/pgparser/internal

cd "$project_dir"
./tools/build-reference.sh "$reference"
./mvnw -q -B test-compile
./mvnw -q -B dependency:build-classpath \
    -Dmdep.includeScope=test -Dmdep.outputFile=target/test-classpath.txt

java -cp "target/test-classes:target/classes:$(cat target/test-classpath.txt)" \
    org.sqlcj.pgparser.internal.AnswerRecorder "$reference/pg_parser_reference" "$resources"

echo "recorded into $resources"
