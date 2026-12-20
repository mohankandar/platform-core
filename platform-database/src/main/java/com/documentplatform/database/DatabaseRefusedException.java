package com.documentplatform.database;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.errors.PlatformCode;
import com.documentplatform.errors.PlatformError;

import java.util.Map;

/**
 * A database address, a pool or a time limit that may not be used. The message is the code and its cause with the
 * safe details filled in (a setting, a parameter or a pool name; never the address).
 */
public final class DatabaseRefusedException extends IllegalStateException implements HasPlatformCode {

    private final DatabaseCode code;
    private final Map<String, String> details;

    public DatabaseRefusedException(DatabaseCode code, Map<String, String> details) {
        super(code.name() + ": " + PlatformError.fill(code, details) + " " + code.fix());
        this.code = code;
        this.details = Map.copyOf(details);
    }

    @Override
    public PlatformCode platformCode() {
        return code;
    }

    /** The safe details the cause names. */
    public Map<String, String> details() {
        return details;
    }
}
