/*
 * A stand-in <syslog.h> for wasm32-wasip1, which wasi-libc does not have.
 *
 * PostgreSQL's pg_config.h defines HAVE_SYSLOG on every non-Windows platform,
 * so elog.c and guc_tables.c include <syslog.h>. libpg_query keeps no syslog
 * code: the only name either file reads is the LOG_LOCAL0 facility that
 * DEFAULT_SYSLOG_FACILITY names. This header is reached with -idirafter, so
 * no libpg_query source changes.
 */

#ifndef PG_PARSER_WASI_SYSLOG_H
#define PG_PARSER_WASI_SYSLOG_H

#define LOG_LOCAL0 (16 << 3)

#endif
