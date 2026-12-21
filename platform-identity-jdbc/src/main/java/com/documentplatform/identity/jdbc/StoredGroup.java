package com.documentplatform.identity.jdbc;

/**
 * How a grant's group ID is kept in {@code idn_group_grant} and {@code idn_platform_grant}: always with a mark the
 * stores add, never as written. Reads and sign-in take only marked rows, so a row written before group IDs were
 * required grants nothing and is not listed, whatever its text. Such a row is kept, and removing its group removes it.
 */
final class StoredGroup {

    /** Added to every group ID the stores write; the column allows 200 characters, the ID at most 197. */
    static final String MARK = "id:";

    /**
     * The SQL condition for one group's rows when removing it, with two parameters: its marked form, and its plain
     * form, which matches only an unmarked row from before (never another group's marked row, when this ID starts
     * with the mark).
     */
    static final String ROW = "(external_group = ? or (external_group = ? and left(external_group, 3) <> '" + MARK
            + "'))";

    /** The SQL condition that keeps only marked rows of the table alias given. */
    static String marked(String alias) {
        return "left(" + alias + ".external_group, 3) = '" + MARK + "'";
    }

    private StoredGroup() {
    }

    /** The value written for a group ID. */
    static String of(String groupId) {
        return MARK + groupId;
    }

    /** The group ID of a marked value read back. */
    static String idOf(String stored) {
        if (!stored.startsWith(MARK)) throw new IllegalStateException("an unmarked group row was read");
        return stored.substring(MARK.length());
    }
}
