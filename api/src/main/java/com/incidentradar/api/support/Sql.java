package com.incidentradar.api.support;

/** Small helpers for the SQL the services write by hand. */
public final class Sql {

    private Sql() {}

    /**
     * A LIKE pattern matching {@code text} anywhere, with its own {@code %}, {@code _} and {@code \} taken literally
     * (backslash is PostgreSQL's default LIKE escape).
     */
    public static String contains(String text) {
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
