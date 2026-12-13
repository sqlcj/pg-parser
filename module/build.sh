#!/bin/sh
#
# Builds libpg_query 18.1.0 for wasm32-wasip1 and installs the module at
# src/main/wasm/pg_query.wasm, where it is committed, together with the pinned
# release's own protobuf/pg_query.proto at src/main/proto/pg_query.proto, which
# the Maven build generates the parse tree from. The Maven build only compiles
# the committed module, so building the library needs no wasi-sdk.
#
# Usage:
#
#   module/build.sh            build and install the module and the proto
#   module/build.sh --check    build and compare both with the committed ones
#
# The two pinned archives are downloaded into an ignored cache and checked
# against their SHA-256 values. Set PG_PARSER_CACHE to share one cache between
# checkouts; everything else is written under module/build.
#
# The module is reproducible: every path the compiler records comes from the
# unpacked source tree, which is entered before anything is compiled, and the
# object files are linked in a fixed order.

set -e

libpg_query_version=18.1.0
libpg_query_sha256=2d3486cf6a9d3955b53e66235db39d62b54216c820cd392ab66dc842c5b1316d
libpg_query_url=https://github.com/pganalyze/libpg_query/archive/refs/tags/$libpg_query_version.tar.gz
libpg_query_archive=libpg_query-$libpg_query_version.tar.gz

wasi_sdk_version=34.0
wasi_sdk_sha256=b761e3a0721dbae9c09a0059e5fdb2bf917d1b4a8a7b430fb3b5aafb0984b2c4
wasi_sdk_archive=wasi-sdk-$wasi_sdk_version-x86_64-linux.tar.gz
wasi_sdk_url=https://github.com/WebAssembly/wasi-sdk/releases/download/wasi-sdk-${wasi_sdk_version%%.*}/$wasi_sdk_archive

module_dir=$(cd "$(dirname "$0")" && pwd)
project_dir=$(cd "$module_dir/.." && pwd)
build=$module_dir/build
cache=${PG_PARSER_CACHE:-$module_dir/cache}
committed=$project_dir/src/main/wasm/pg_query.wasm
committed_proto=$project_dir/src/main/proto/pg_query.proto
jobs=$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)

check_only=no

if [ "$1" = "--check" ]; then
    check_only=yes
elif [ -n "$1" ]; then
    echo "usage: $0 [--check]" >&2
    exit 2
fi

# --- the pinned archives ------------------------------------------------------

fetch() {
    name=$1
    url=$2
    want=$3

    if [ ! -f "$cache/$name" ]; then
        echo "downloading $name"
        curl --fail --location --silent --show-error --output "$cache/$name.part" "$url"
        mv "$cache/$name.part" "$cache/$name"
    fi

    got=$(sha256sum "$cache/$name" | cut -d' ' -f1)

    if [ "$got" != "$want" ]; then
        echo "$name: sha256 $got, expected $want" >&2
        exit 1
    fi

    echo "$name: sha256 $got"
}

mkdir -p "$cache"
fetch "$libpg_query_archive" "$libpg_query_url" "$libpg_query_sha256"
fetch "$wasi_sdk_archive" "$wasi_sdk_url" "$wasi_sdk_sha256"

sdk=$cache/wasi-sdk-$wasi_sdk_version-x86_64-linux
clang=$sdk/bin/clang

if [ ! -x "$clang" ]; then
    echo "unpacking $wasi_sdk_archive"
    rm -rf "$sdk"
    tar -xzf "$cache/$wasi_sdk_archive" -C "$cache"
fi

# --- the source tree ----------------------------------------------------------

rm -rf "$build"
mkdir -p "$build/obj"
tar -xzf "$cache/$libpg_query_archive" -C "$build"

source_dir=$build/libpg_query-$libpg_query_version

# The protobuf definition, taken from the archive before the WASI patch runs,
# so that it is the pinned release's own file and nothing else. The patch does
# not touch it; reading it from the archive says so.
tar -xzOf "$cache/$libpg_query_archive" \
    "libpg_query-$libpg_query_version/protobuf/pg_query.proto" > "$build/pg_query.proto"

patch -d "$source_dir" -p1 --no-backup-if-mismatch < "$module_dir/libpg_query-wasi.patch"

# The entry layer is compiled from inside the source tree, with a relative
# path, so that every __FILE__ the module records is relative.
mkdir -p "$source_dir/pg_parser"
cp "$module_dir/src/pg_parser_entry.c" "$module_dir/src/pg_parser_entry.h" "$source_dir/pg_parser/"

cd "$source_dir"

# The Makefile's own source set, in a fixed order, plus the entry layer.
{
    ls src/*.c src/postgres/*.c | LC_ALL=C sort
    echo vendor/xxhash/xxhash.c
    echo vendor/upb/upb.c
    echo vendor/upb/third_party/utf8_range/utf8_range.c
    echo protobuf/pg_query.upb_minitable.c
    echo pg_parser/pg_parser_entry.c
} > "$build/sources.txt"

# --- compile ------------------------------------------------------------------

cat > "$build/compile-one.sh" <<EOF
#!/bin/sh
set -e
cd "$source_dir"
"$clang" --target=wasm32-wasip1 -O3 \\
    -I. -I./vendor -I./vendor/upb -I./vendor/upb/third_party/utf8_range \\
    -I./src/include -I./src/postgres/include -idirafter "$module_dir/include-wasi" \\
    -Wall -Wno-unused-function -Wno-unused-value -Wno-unused-variable \\
    -fno-strict-aliasing -fwrapv \\
    -mllvm -wasm-enable-sjlj -mllvm -wasm-use-legacy-eh=false \\
    -D_WASI_EMULATED_PROCESS_CLOCKS -D_WASI_EMULATED_MMAN \\
    -D_WASI_EMULATED_SIGNAL -D_WASI_EMULATED_GETPID \\
    -c "\$1" -o "$build/obj/\$(echo "\$1" | tr '/' '_' | sed 's/\\.c\$/.o/')"
EOF
chmod +x "$build/compile-one.sh"

echo "compiling $(wc -l < "$build/sources.txt") sources over $jobs jobs"
xargs -a "$build/sources.txt" "-P$jobs" -n1 "$build/compile-one.sh" \
    2> "$build/compile-warnings.txt"
echo "compiler warnings: $(grep -c 'warning:' "$build/compile-warnings.txt" || true)"

# --- link ---------------------------------------------------------------------

sed 's|/|_|g; s|\.c$|.o|; s|^|'"$build"'/obj/|' "$build/sources.txt" > "$build/objects.txt"

echo "linking"
"$clang" --target=wasm32-wasip1 -O3 -mexec-model=reactor \
    -o "$build/pg_query.wasm" @"$build/objects.txt" \
    -lsetjmp -lwasi-emulated-process-clocks -lwasi-emulated-mman \
    -lwasi-emulated-signal -lwasi-emulated-getpid \
    -Wl,-z,stack-size=8388608 -Wl,-Map="$build/link.map" -Wl,--strip-debug \
    -Wl,--export=pg_parser_parse_protobuf \
    -Wl,--export=pg_parser_free_parse_protobuf \
    -Wl,--export=pg_parser_split_with_scanner \
    -Wl,--export=pg_parser_free_split_with_scanner \
    -Wl,--export=pg_parser_scan \
    -Wl,--export=pg_parser_free_scan \
    -Wl,--export=malloc -Wl,--export=free

sha=$(sha256sum "$build/pg_query.wasm" | cut -d' ' -f1)
size=$(wc -c < "$build/pg_query.wasm")
echo "module: $size bytes, sha256 $sha"

proto_sha=$(sha256sum "$build/pg_query.proto" | cut -d' ' -f1)
echo "proto: $(wc -c < "$build/pg_query.proto") bytes, sha256 $proto_sha"

if [ "$check_only" = yes ]; then
    if [ ! -f "$committed" ]; then
        echo "no committed module at $committed" >&2
        exit 1
    fi

    if cmp -s "$build/pg_query.wasm" "$committed"; then
        echo "the committed module is byte-identical to this build"
    else
        echo "the committed module differs from this build" >&2
        exit 1
    fi

    if [ ! -f "$committed_proto" ]; then
        echo "no committed proto at $committed_proto" >&2
        exit 1
    fi

    if cmp -s "$build/pg_query.proto" "$committed_proto"; then
        echo "the committed proto is byte-identical to the archive's"
    else
        echo "the committed proto differs from the archive's" >&2
        exit 1
    fi
else
    mkdir -p "$(dirname "$committed")"
    cp "$build/pg_query.wasm" "$committed"
    chmod 644 "$committed"
    printf '%s  %s\n' "$sha" "pg_query.wasm" > "$module_dir/pg_query.wasm.sha256"
    echo "installed $committed"

    mkdir -p "$(dirname "$committed_proto")"
    cp "$build/pg_query.proto" "$committed_proto"
    chmod 644 "$committed_proto"
    echo "installed $committed_proto"
fi
