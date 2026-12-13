/*
 * The entry layer's one answer type, shared by the WebAssembly module and the
 * native reference program.
 */

#ifndef PG_PARSER_ENTRY_H
#define PG_PARSER_ENTRY_H

#include <stdint.h>

typedef struct {
	int32_t failed;			/* 1 when libpg_query reported an error */
	int32_t cursorpos;		/* PostgreSQL's cursorpos, when failed */
	char *message;			/* PostgreSQL's message, when failed */
	unsigned char *data;	/* the answer's bytes, when not failed */
	uint32_t length;		/* the answer's byte length */
} PgParserAnswer;

PgParserAnswer *pg_parser_parse_protobuf(const char *input);
void pg_parser_free_parse_protobuf(PgParserAnswer *answer);

PgParserAnswer *pg_parser_split_with_scanner(const char *input);
void pg_parser_free_split_with_scanner(PgParserAnswer *answer);

PgParserAnswer *pg_parser_scan(const char *input);
void pg_parser_free_scan(PgParserAnswer *answer);

#endif
