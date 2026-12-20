package com.documentplatform.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CsvCellsTest {

    @Test
    void aCellThatWouldStartAFormulaIsShownAsText() {
        for (String formula : new String[]{"=1+1", "+1", "-1", "@SUM(A1)", "  =1+1"}) {
            assertEquals("'" + formula, CsvCells.neutralise(formula), formula);
        }
    }

    /** Design chat 16:37 (c): some spreadsheets drop a leading tab or carriage return and read what follows. */
    @Test
    void aLeadingTabOrCarriageReturnIsCaughtToo() {
        for (String formula : new String[]{"\t=1+1", "\r=1+1", "\tplain", "\rplain", "  \t=1+1"}) {
            assertEquals("'" + formula, CsvCells.neutralise(formula), formula.replace("\t", "\\t").replace("\r", "\\r"));
        }
    }

    @Test
    void anOrdinaryCellIsLeftAlone() {
        for (String plain : new String[]{"", "   ", "Invoice 1-2", "a=b", "café", "1.5"}) {
            assertEquals(plain, CsvCells.neutralise(plain), plain);
        }
        assertNull(CsvCells.neutralise(null));
    }

    @Test
    void aQuotedCellDoublesItsQuotesAndIsNeutralised() {
        assertEquals("\"'=\"\"x\"\"\"", CsvCells.quoted("=\"x\""));
        assertEquals("\"say \"\"hi\"\"\"", CsvCells.quoted("say \"hi\""));
        assertEquals("", CsvCells.quoted(null));
    }

    @Test
    void theTooLargeExceptionCarriesItsCodeAndLimit() {
        RequestTooLargeException e = new RequestTooLargeException(2048);
        assertEquals(WebCode.WEB_REQUEST_TOO_LARGE, e.platformCode());
        assertEquals(2048, e.limit());
        assertEquals(413, WebCode.WEB_REQUEST_TOO_LARGE.httpStatus().getAsInt());
    }
}
