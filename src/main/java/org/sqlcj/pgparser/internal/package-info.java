/**
 * This library's own internals: the WebAssembly module's entry points and the reader that turns
 * libpg_query's protobuf answers into the records in {@link org.sqlcj.pgparser.nodes}.
 *
 * <p>This package is internal. The module descriptor does not export it, and on the class path,
 * where every package is readable, nothing here is API: a type, a member, or the whole package may
 * change or go in any release. The API is {@link org.sqlcj.pgparser}.
 */
@NullMarked
package org.sqlcj.pgparser.internal;

import org.jspecify.annotations.NullMarked;
