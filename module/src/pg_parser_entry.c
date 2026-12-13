/*
 * The entry layer the WebAssembly module exports, and the only C this
 * repository owns inside the module.
 *
 * Three libpg_query functions are reached: pg_query_parse_protobuf,
 * pg_query_split_with_scanner, and pg_query_scan. Each answers into one
 * PgParserAnswer that the caller frees with the matching free function.
 * Nothing is interpreted here: the protobuf bytes, the statement locations
 * and lengths, and a failure's message and cursorpos are passed through
 * exactly as libpg_query gives them.
 *
 * The native reference program links this same file against an unpatched
 * libpg_query built with its own Makefile, so both sides of the comparison
 * call the library the same way.
 */

#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "pg_query.h"

#include "pg_parser_entry.h"

/*
 * The Java side reads these fields straight out of the module's memory, so
 * the wasm32 layout is asserted here rather than assumed there.
 */
#ifdef __wasi__
_Static_assert(sizeof(PgParserAnswer) == 20, "unexpected PgParserAnswer size");
_Static_assert(offsetof(PgParserAnswer, failed) == 0, "unexpected failed offset");
_Static_assert(offsetof(PgParserAnswer, cursorpos) == 4, "unexpected cursorpos offset");
_Static_assert(offsetof(PgParserAnswer, message) == 8, "unexpected message offset");
_Static_assert(offsetof(PgParserAnswer, data) == 12, "unexpected data offset");
_Static_assert(offsetof(PgParserAnswer, length) == 16, "unexpected length offset");
#endif

static PgParserAnswer *answer_new(void)
{
	PgParserAnswer *answer = malloc(sizeof(PgParserAnswer));

	if (answer != NULL) {
		answer->failed = 0;
		answer->cursorpos = 0;
		answer->message = NULL;
		answer->data = NULL;
		answer->length = 0;
	}

	return answer;
}

/* Copies PostgreSQL's message and cursorpos into the answer, unchanged. */
static PgParserAnswer *answer_failure(const PgQueryError *error)
{
	PgParserAnswer *answer = answer_new();
	const char *message;
	size_t length;

	if (answer == NULL) {
		return NULL;
	}

	message = error->message == NULL ? "" : error->message;
	length = strlen(message);
	answer->failed = 1;
	answer->cursorpos = error->cursorpos;
	answer->message = malloc(length + 1);

	if (answer->message == NULL) {
		free(answer);

		return NULL;
	}

	memcpy(answer->message, message, length + 1);

	return answer;
}

/* Reserves the answer's bytes, which the caller then fills. */
static PgParserAnswer *answer_room(size_t length)
{
	PgParserAnswer *answer = answer_new();

	if (answer == NULL) {
		return NULL;
	}

	/* malloc(0) may answer NULL, which the caller cannot tell from failure. */
	answer->data = malloc(length + 1);

	if (answer->data == NULL) {
		free(answer);

		return NULL;
	}

	answer->length = (uint32_t) length;

	return answer;
}

static PgParserAnswer *answer_bytes(const char *bytes, size_t length)
{
	PgParserAnswer *answer = answer_room(length);

	if (answer != NULL && length > 0) {
		memcpy(answer->data, bytes, length);
	}

	return answer;
}

static void answer_free(PgParserAnswer *answer)
{
	if (answer == NULL) {
		return;
	}

	free(answer->message);
	free(answer->data);
	free(answer);
}

PgParserAnswer *pg_parser_parse_protobuf(const char *input)
{
	PgQueryProtobufParseResult result = pg_query_parse_protobuf(input);
	PgParserAnswer *answer;

	if (result.error != NULL) {
		answer = answer_failure(result.error);
	} else {
		answer = answer_bytes(result.parse_tree.data, result.parse_tree.len);
	}

	pg_query_free_protobuf_parse_result(result);

	return answer;
}

void pg_parser_free_parse_protobuf(PgParserAnswer *answer)
{
	answer_free(answer);
}

/*
 * The data is one pair of 32-bit little-endian integers per statement, the
 * stmt_location and the stmt_len libpg_query reports, in its order.
 */
PgParserAnswer *pg_parser_split_with_scanner(const char *input)
{
	PgQuerySplitResult result = pg_query_split_with_scanner(input);
	PgParserAnswer *answer;

	if (result.error != NULL) {
		answer = answer_failure(result.error);
	} else {
		answer = answer_room((size_t) result.n_stmts * 8);

		if (answer != NULL) {
			for (int i = 0; i < result.n_stmts; i++) {
				uint32_t location = (uint32_t) result.stmts[i]->stmt_location;
				uint32_t stmt_len = (uint32_t) result.stmts[i]->stmt_len;

				for (int b = 0; b < 4; b++) {
					answer->data[i * 8 + b] = (unsigned char) (location >> (8 * b));
					answer->data[i * 8 + 4 + b] = (unsigned char) (stmt_len >> (8 * b));
				}
			}
		}
	}

	pg_query_free_split_result(result);

	return answer;
}

void pg_parser_free_split_with_scanner(PgParserAnswer *answer)
{
	answer_free(answer);
}

PgParserAnswer *pg_parser_scan(const char *input)
{
	PgQueryScanResult result = pg_query_scan(input);
	PgParserAnswer *answer;

	if (result.error != NULL) {
		answer = answer_failure(result.error);
	} else {
		answer = answer_bytes(result.pbuf.data, result.pbuf.len);
	}

	pg_query_free_scan_result(result);

	return answer;
}

void pg_parser_free_scan(PgParserAnswer *answer)
{
	answer_free(answer);
}
