/*
 * The native reference program.
 *
 * It links the same entry layer the WebAssembly module exports against an
 * unpatched libpg_query 18.1.0 built with the library's own Makefile, so both
 * sides of the comparison call libpg_query the same way. It answers requests
 * on stdin and writes the answers to stdout, each as the entry layer wrote it.
 *
 * A request is one operation byte, 'P' (parse to protobuf), 'S' (split with
 * the scanner), 'T' (scan), or 'Q' (quit), and for the first three a 32-bit
 * little-endian length followed by that many bytes of SQL.
 *
 * An answer is 'K', a 32-bit little-endian length, and that many bytes, or
 * 'E', a 32-bit little-endian cursorpos, a 32-bit little-endian message
 * length, and the message.
 */

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "pg_parser_entry.h"

static void fail(const char *why)
{
	fprintf(stderr, "pg_parser_reference: %s\n", why);
	exit(2);
}

static uint32_t read_u32(void)
{
	unsigned char bytes[4];

	if (fread(bytes, 1, 4, stdin) != 4) {
		fail("short length");
	}

	return (uint32_t) bytes[0] | (uint32_t) bytes[1] << 8 | (uint32_t) bytes[2] << 16
		| (uint32_t) bytes[3] << 24;
}

static void write_u32(uint32_t value)
{
	unsigned char bytes[4];

	for (int i = 0; i < 4; i++) {
		bytes[i] = (unsigned char) (value >> (8 * i));
	}

	if (fwrite(bytes, 1, 4, stdout) != 4) {
		fail("could not write a length");
	}
}

static void write_bytes(const void *data, size_t length)
{
	if (length > 0 && fwrite(data, 1, length, stdout) != length) {
		fail("could not write an answer");
	}
}

static void write_answer(const PgParserAnswer *answer)
{
	if (answer == NULL) {
		fail("out of memory");
	}

	if (answer->failed) {
		size_t length = strlen(answer->message);

		putchar('E');
		write_u32((uint32_t) answer->cursorpos);
		write_u32((uint32_t) length);
		write_bytes(answer->message, length);
	} else {
		putchar('K');
		write_u32(answer->length);
		write_bytes(answer->data, answer->length);
	}
}

int main(void)
{
	for (;;) {
		int op = getchar();
		char *input;
		uint32_t length;

		if (op == EOF || op == 'Q') {
			break;
		}

		length = read_u32();
		input = malloc((size_t) length + 1);

		if (input == NULL) {
			fail("out of memory");
		}

		if (length > 0 && fread(input, 1, length, stdin) != length) {
			fail("short request");
		}

		input[length] = '\0';

		switch (op) {
			case 'P': {
				PgParserAnswer *answer = pg_parser_parse_protobuf(input);

				write_answer(answer);
				pg_parser_free_parse_protobuf(answer);
				break;
			}
			case 'S': {
				PgParserAnswer *answer = pg_parser_split_with_scanner(input);

				write_answer(answer);
				pg_parser_free_split_with_scanner(answer);
				break;
			}
			case 'T': {
				PgParserAnswer *answer = pg_parser_scan(input);

				write_answer(answer);
				pg_parser_free_scan(answer);
				break;
			}
			default:
				fail("unknown operation");
		}

		free(input);
		fflush(stdout);
	}

	return 0;
}
