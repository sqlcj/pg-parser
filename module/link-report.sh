#!/bin/sh
#
# Groups the linker's map by where each byte of the module came from. The
# NOTICE's list of third-party parts is checked against this, so run it after
# module/build.sh, which writes module/build/link.map.
#
# Usage: module/link-report.sh [link map]

set -e

module_dir=$(cd "$(dirname "$0")" && pwd)
map=${1:-$module_dir/build/link.map}

if [ ! -f "$map" ]; then
    echo "no link map at $map; run module/build.sh first" >&2
    exit 1
fi

awk '
function hex(s,    i, c, n, d) {
    d = 0

    for (i = 1; i <= length(s); i++) {
        c = tolower(substr(s, i, 1))
        n = index("0123456789abcdef", c) - 1

        if (n < 0) {
            return -1
        }

        d = d * 16 + n
    }

    return d
}

$4 ~ /:[(]/ {
    size = hex($3)

    if (size < 0) {
        next
    }

    split($4, parts, ":[(]")
    count = split(parts[1], path, "/")
    object = path[count]

    if (object ~ /^src_postgres_/) {
        origin = "PostgreSQL, extracted into libpg_query/src/postgres"
    } else if (object ~ /^vendor_upb/ || object ~ /minitable/) {
        origin = "upb and the generated protobuf mini-tables"
    } else if (object ~ /^vendor_xxhash/) {
        origin = "xxhash"
    } else if (object ~ /utf8_range/) {
        origin = "utf8_range"
    } else if (object ~ /pg_parser_entry/) {
        origin = "this repository, the entry layer"
    } else if (object ~ /clang_rt/) {
        origin = "LLVM compiler runtime (libclang_rt.builtins.a)"
    } else if (object ~ /[.]a[(]/ || object ~ /^crt1/) {
        split(object, archive, "[(]")
        origin = "wasi-libc (" archive[1] ")"
    } else {
        origin = "libpg_query, its own sources"
    }

    bytes[origin] += size
    total += size
}

END {
    for (origin in bytes) {
        printf "%10d  %5.1f%%  %s\n", bytes[origin], 100 * bytes[origin] / total, origin
    }

    printf "%10d  100.0%%  total\n", total
}
' "$map" | sort -rn
