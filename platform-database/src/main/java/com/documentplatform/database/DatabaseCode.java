package com.documentplatform.database;

import com.documentplatform.errors.PlatformCode;

/**
 * Why a database address, a pool or a time limit may not be used. Every one stops the app's start or the command; the
 * details name a setting, a parameter or a pool, never the address itself, which can name internal hosts.
 */
public enum DatabaseCode implements PlatformCode {
    /** The address is not a {@code jdbc:postgresql:} address. */
    DATABASE_NOT_POSTGRESQL,
    /** The database is on another machine and the address does not ask for TLS that checks the server. */
    DATABASE_TLS_REQUIRED,
    /** A driver parameter replaces the driver's own check of the server's certificate or name. */
    DATABASE_SERVER_CHECK_REPLACED,
    /** A parameter names the host, port or a service entry, which the driver uses instead of the address's host. */
    DATABASE_HOST_IN_PARAMETERS,
    /** A time limit is missing, not whole seconds above 0, or longer than the platform's. */
    DATABASE_TIME_LIMIT_INVALID,
    /** The connection would give up on a statement before the database cuts it. */
    DATABASE_TIME_LIMITS_OUT_OF_ORDER,
    /** A setting of the app's pool or address would replace the time limits. */
    DATABASE_TIME_LIMITS_REPLACED,
    /** A pool was already running before its time limits could be set. */
    DATABASE_POOL_STARTED,
    /** A pool has no JDBC address that can be checked. */
    DATABASE_POOL_ADDRESS_UNKNOWN,
    /** A parameter or driver property the rule reads is spelt differently from the driver's own name. */
    DATABASE_PARAMETER_MISSPELT
}
