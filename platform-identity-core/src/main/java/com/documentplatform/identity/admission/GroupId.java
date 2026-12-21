package com.documentplatform.identity.admission;

import java.util.Optional;

/**
 * A grant's group is the login system's permanent group ID, never a group name.
 *
 * <p>Names can be created, renamed and reused by anyone who manages the customer's directory groups, so a name never
 * grants a role. Permanent IDs are assigned by the login system and cannot be chosen. A grant matches a value of the
 * verified groups claim only when the two are exactly equal.
 *
 * <p>This class only <em>refuses</em>: a value that is plainly a name or a path, because it holds a space or other white
 * space, a {@code /}, a {@code \} or a {@code ,} (a directory path or DN), is never stored as a grant and never matches
 * one. A value that passes is not trusted for its look; it still has to equal the token's value exactly, and the
 * installation must configure its login system to send permanent IDs.
 */
public final class GroupId {

    /** The longest group ID: the stores add a 3-character mark, and the column holds 200. */
    public static final int MAX_LENGTH = 197;

    private GroupId() {
    }

    /**
     * Why a value cannot be a grant's group ID, or empty when nothing refuses it. The reason never repeats the value.
     */
    public static Optional<String> problem(String value) {
        if (value == null || value.isEmpty()) return Optional.of("the group ID is empty");
        if (value.length() > MAX_LENGTH) return Optional.of("the group ID is longer than " + MAX_LENGTH + " characters");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)) {
                return Optional.of("the group holds a space or a control character, so it is a name, not a permanent "
                        + "group ID");
            }
            if (c == '/' || c == '\\' || c == ',') {
                return Optional.of("the group holds '" + c + "', so it is a path or a directory name, not a permanent "
                        + "group ID");
            }
        }
        return Optional.empty();
    }

    /** Whether nothing refuses the value. This never makes a value trusted; it only rules names out. */
    public static boolean isAllowed(String value) {
        return problem(value).isEmpty();
    }

    /**
     * Checks a group before a grant is stored.
     *
     * @throws IllegalArgumentException naming the reason (never the value) when the value is plainly not a group ID
     */
    public static String require(String value) {
        problem(value).ifPresent(reason -> {
            throw new IllegalArgumentException("A grant's group must be the login system's permanent group ID: "
                    + reason);
        });
        return value;
    }
}
