/*
 * A stand-in <netdb.h> for wasm32-wasip1, which wasi-libc does not have.
 *
 * libpg_query's extracted PostgreSQL sources include <netdb.h> through
 * libpq/pqcomm.h and common/ip.h. Neither header needs more than an
 * incomplete struct addrinfo and NI_MAXHOST, because the functions that use
 * them (pg_getaddrinfo_all and pg_getnameinfo_all) are only declared and are
 * never reached from the parser. This header is reached with -idirafter, so
 * no libpg_query source changes.
 */

#ifndef PG_PARSER_WASI_NETDB_H
#define PG_PARSER_WASI_NETDB_H

struct addrinfo;

/* replication/walreceiver.h sizes a host-name buffer with NI_MAXHOST. */
#define NI_MAXHOST 1025

#endif
