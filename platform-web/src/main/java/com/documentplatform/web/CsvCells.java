package com.documentplatform.web;

/**
 * Cells for a CSV file that people open in a spreadsheet.
 *
 * <p>A spreadsheet reads a cell as a formula when it starts with {@code =}, {@code +}, {@code -} or {@code @}, even
 * inside quotes, and some read one that starts with a tab or a carriage return the same way (the character is dropped
 * and what follows is read). Such a cell, after any leading spaces, gets a leading {@code '} so it is shown as text.
 * A cell that is only spaces, or empty, is left as it is. Only for CSV; JSON needs none of this.
 *
 * <p>A negative number such as {@code -5} becomes {@code '-5} on purpose: a cell is text here, and a number cannot
 * be told from a formula by its first character (OWASP's CSV injection advice accepts this).
 */
public final class CsvCells {

    private CsvCells() {
    }

    /** The value with a leading {@code '} when a spreadsheet would otherwise read it as a formula. Null stays null. */
    public static String neutralise(String value) {
        if (value == null) return null;
        int i = 0;
        while (i < value.length() && value.charAt(i) == ' ') i++;
        if (i < value.length() && startsAFormula(value.charAt(i))) return "'" + value;
        return value;
    }

    /** A quoted, neutralised cell: inner quotes doubled. Null is an empty cell. */
    public static String quoted(String value) {
        if (value == null) return "";
        return "\"" + neutralise(value).replace("\"", "\"\"") + "\"";
    }

    private static boolean startsAFormula(char c) {
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r';
    }
}
