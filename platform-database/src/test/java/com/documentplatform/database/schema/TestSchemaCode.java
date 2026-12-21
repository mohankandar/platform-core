package com.documentplatform.database.schema;

/** Made-up codes for the tests: a module passes its own seven. */
enum TestSchemaCode implements com.documentplatform.errors.PlatformCode {
    TST_TABLES_MISSING, TST_VERSION_UNKNOWN, TST_VERSION_OLDER, TST_VERSION_NEWER, TST_TABLES_INCOMPLETE,
    TST_PRIVILEGES_MISSING, TST_CHECK_FAILED;

    static final SchemaCheck.Codes CODES = new SchemaCheck.Codes(TST_TABLES_MISSING, TST_VERSION_UNKNOWN,
            TST_VERSION_OLDER, TST_VERSION_NEWER, TST_TABLES_INCOMPLETE, TST_PRIVILEGES_MISSING, TST_CHECK_FAILED);
}
