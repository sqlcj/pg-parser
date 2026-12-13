package org.sqlcj.pgparser;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sqlcj.pgparser.nodes.A_Const;
import org.sqlcj.pgparser.nodes.ColumnRef;
import org.sqlcj.pgparser.nodes.IntegerValue;
import org.sqlcj.pgparser.nodes.KeywordKind;
import org.sqlcj.pgparser.nodes.Node;
import org.sqlcj.pgparser.nodes.ParseResult;
import org.sqlcj.pgparser.nodes.RangeVar;
import org.sqlcj.pgparser.nodes.RawStmt;
import org.sqlcj.pgparser.nodes.ResTarget;
import org.sqlcj.pgparser.nodes.ScanToken;
import org.sqlcj.pgparser.nodes.SelectStmt;
import org.sqlcj.pgparser.nodes.StringValue;
import org.sqlcj.pgparser.nodes.Token;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The public API: the tree, the statement boundaries, the tokens, and PostgreSQL's own failure. */
class PgParserTest {

    private static PgParser parser;

    @BeforeAll
    static void start() {
        parser = new PgParser();
    }

    @AfterAll
    static void stop() {
        parser.close();
    }

    @Test
    void parsesASelectIntoPostgresOwnNodes() {
        ParseResult result = parser.parse("SELECT id, 1 FROM users");

        assertEquals(1, result.stmts().size());

        RawStmt statement = result.stmts().get(0);

        assertEquals(0, statement.stmtLocation());
        assertEquals(0, statement.stmtLen());

        SelectStmt select = assertSelect(statement.stmt());

        // Every location is the byte offset of the token in the SQL.
        assertEquals(
            List.of(
                new ResTarget("", List.of(), new ColumnRef(List.of(new StringValue("id")), 7), 7),
                new ResTarget("", List.of(), new A_Const(new IntegerValue(1), false, 11), 11)
            ),
            select.targetList()
        );
        assertEquals(
            List.of(new RangeVar("", "", "users", true, "p", null, 18)),
            select.fromClause()
        );
        assertNull(select.whereClause(), "an absent node is null");
        assertEquals(List.of(), select.sortClause(), "an absent list is empty, never null");
        assertThrows(
            UnsupportedOperationException.class,
            () -> select.targetList().add(null),
            "a list the tree holds is unmodifiable"
        );
    }

    /**
     * {@code SELECT DISTINCT} is PostgreSQL's one-element list holding a C {@code NULL}, which is
     * how it differs from {@code SELECT DISTINCT ON (...)} and from no {@code DISTINCT} at all.
     */
    @Test
    void readsANullListElementAsNull() {
        SelectStmt distinct = assertSelect(statement(parser.parse("SELECT DISTINCT a FROM t")));
        SelectStmt plain = assertSelect(statement(parser.parse("SELECT a FROM t")));
        SelectStmt distinctOn = assertSelect(statement(parser.parse("SELECT DISTINCT ON (a) a FROM t")));

        assertEquals(1, distinct.distinctClause().size());
        assertNull(distinct.distinctClause().get(0));
        assertEquals(List.of(), plain.distinctClause());
        assertEquals(
            List.of(new ColumnRef(List.of(new StringValue("a")), 20)),
            distinctOn.distinctClause()
        );
    }

    @Test
    void tellsANullConstantFromZero() {
        A_Const nothing = assertConstant(parser.parse("SELECT NULL"));
        A_Const zero = assertConstant(parser.parse("SELECT 0"));

        assertTrue(nothing.isnull());
        assertNull(nothing.val(), "a NULL constant holds no value");
        assertFalse(zero.isnull());
        assertEquals(new IntegerValue(0), zero.val());
    }

    @Test
    void carriesPostgresMessageAndCursorPosition() {
        PgParserException failure = assertThrows(PgParserException.class, () -> parser.parse("SELECT FROM"));

        assertEquals("syntax error at end of input", failure.getMessage());
        assertEquals(12, failure.cursorPosition());
    }

    /**
     * PostgreSQL counts a cursor position in characters, that is code points, from 1, so the
     * two-byte ä counts once. The byte offset of {@code FROM} is 13 as well here, because the
     * position counts from 1 and the offset from 0; they are not the same number in general.
     */
    @Test
    void countsACursorPositionInCharacters() {
        String sql = "SELECT 'ä', FROM x";
        PgParserException failure = assertThrows(PgParserException.class, () -> parser.parse(sql));

        assertEquals("syntax error at or near \"FROM\"", failure.getMessage());
        assertEquals(13, failure.cursorPosition());
        assertEquals(
            13,
            sql.codePointCount(0, sql.indexOf("FROM")) + 1,
            "the cursor position counts code points from 1"
        );
        assertEquals(
            13,
            sql.substring(0, sql.indexOf("FROM")).getBytes(StandardCharsets.UTF_8).length,
            "the zero-based byte offset of FROM"
        );
    }

    /** A statement location is a byte offset, so the two-byte ä counts twice. */
    @Test
    void splitsStatementsAtByteOffsets() {
        assertEquals(
            List.of(new StatementLocation(0, 11), new StatementLocation(12, 9)),
            parser.split("SELECT 'ä'; SELECT 2")
        );
        assertEquals(List.of(), parser.split(""));
    }

    @Test
    void scansIntoTokens() {
        assertEquals(
            List.of(
                new ScanToken(0, 6, Token.SELECT, KeywordKind.RESERVED_KEYWORD),
                new ScanToken(7, 11, Token.SCONST, KeywordKind.NO_KEYWORD),
                new ScanToken(12, 16, Token.FROM, KeywordKind.RESERVED_KEYWORD),
                new ScanToken(17, 18, Token.IDENT, KeywordKind.NO_KEYWORD)
            ),
            parser.scan("SELECT 'ä' FROM t").tokens()
        );
    }

    @Test
    void answersAgainAfterAFailure() {
        ParseResult before = parser.parse("SELECT 1");

        assertThrows(PgParserException.class, () -> parser.parse("SELECT FROM"));
        assertEquals(before, parser.parse("SELECT 1"));
        assertEquals(2, parser.scan("SELECT 1").tokens().size());
    }

    @Test
    void closeStopsTheParser() {
        PgParser closed = new PgParser();

        closed.parse("SELECT 1");
        closed.close();
        closed.close();

        assertThrows(IllegalStateException.class, () -> closed.parse("SELECT 1"));
    }

    private static Node statement(ParseResult result) {
        assertEquals(1, result.stmts().size());

        return result.stmts().get(0).stmt();
    }

    private static SelectStmt assertSelect(Node node) {
        return assertInstanceOf(SelectStmt.class, node, "not a SelectStmt");
    }

    private static A_Const assertConstant(ParseResult result) {
        SelectStmt select = assertSelect(statement(result));

        assertEquals(1, select.targetList().size());

        ResTarget target = assertInstanceOf(
            ResTarget.class,
            select.targetList().get(0),
            "not a ResTarget"
        );

        return assertInstanceOf(A_Const.class, target.val(), "not an A_Const");
    }
}
