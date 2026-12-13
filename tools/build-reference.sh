#!/bin/sh
#
# Builds the native reference: libpg_query 18.1.0 from the pinned archive,
# unpatched, with its own Makefile, and the reference program linked against
# it. It also copies out libpg_query's own regression SQL.
#
# Usage: tools/build-reference.sh <output directory>
#
# Only the "reference" Maven profile runs this, so the default build needs no
# C compiler.

set -e

libpg_query_version=18.1.0
libpg_query_sha256=2d3486cf6a9d3955b53e66235db39d62b54216c820cd392ab66dc842c5b1316d
libpg_query_url=https://github.com/pganalyze/libpg_query/archive/refs/tags/$libpg_query_version.tar.gz
libpg_query_archive=libpg_query-$libpg_query_version.tar.gz

tools_dir=$(cd "$(dirname "$0")" && pwd)
project_dir=$(cd "$tools_dir/.." && pwd)
cache=${PG_PARSER_CACHE:-$project_dir/module/cache}
jobs=$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)

if [ -z "$1" ]; then
    echo "usage: $0 <output directory>" >&2
    exit 2
fi

mkdir -p "$1"
out=$(cd "$1" && pwd)
program=$out/pg_parser_reference
source_dir=$out/libpg_query-$libpg_query_version

mkdir -p "$cache"

if [ ! -f "$cache/$libpg_query_archive" ]; then
    echo "downloading $libpg_query_archive"
    curl --fail --location --silent --show-error \
        --output "$cache/$libpg_query_archive.part" "$libpg_query_url"
    mv "$cache/$libpg_query_archive.part" "$cache/$libpg_query_archive"
fi

got=$(sha256sum "$cache/$libpg_query_archive" | cut -d' ' -f1)

if [ "$got" != "$libpg_query_sha256" ]; then
    echo "$libpg_query_archive: sha256 $got, expected $libpg_query_sha256" >&2
    exit 1
fi

if [ -x "$program" ] \
    && [ "$program" -nt "$tools_dir/pg_parser_reference.c" ] \
    && [ "$program" -nt "$project_dir/module/src/pg_parser_entry.c" ]; then
    echo "the native reference is up to date: $program"
    exit 0
fi

rm -rf "$source_dir" "$out/postgres_regress"
tar -xzf "$cache/$libpg_query_archive" -C "$out"

echo "building libpg_query $libpg_query_version natively, unpatched"
make -C "$source_dir" "-j$jobs" build > "$out/make.log" 2>&1 \
    || { tail -40 "$out/make.log"; exit 1; }

echo "building the reference program"
cc -O2 -Wall -Wextra -o "$program" \
    "$tools_dir/pg_parser_reference.c" "$project_dir/module/src/pg_parser_entry.c" \
    -I"$source_dir" -I"$project_dir/module/src" -L"$source_dir" -lpg_query -lm

cp -a "$source_dir/test/sql/postgres_regress" "$out/postgres_regress"

echo "native reference: $program"
echo "regression SQL: $out/postgres_regress ($(ls "$out/postgres_regress" | wc -l) files)"
