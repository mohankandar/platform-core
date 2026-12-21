package com.documentplatform.jobs.jdbc;

import com.documentplatform.errors.HasPlatformCode;
import com.documentplatform.jobs.JobCode;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The start-up check of job_lease, on platform-database's SchemaCheck with the jobs' own codes. */
class JobSchemaTest {

    private static JobCode refused(Supplier<javax.sql.DataSource> ds) {
        JobSchemaException e = assertThrows(JobSchemaException.class, () -> JobSchema.verify(ds.get()));
        assertEquals(e.code(), HasPlatformCode.codeOf(e).orElseThrow());
        return e.code();
    }

    @Test
    void theMigratedTablesWithTheRightsPass() {
        Pg db = Pg.migrated();
        assertDoesNotThrow(() -> JobSchema.verify(db.appUser("select, insert, update")));
    }

    @Test
    void anEmptySchemaHasNoTables() {
        Pg db = Pg.empty();
        assertEquals(JobCode.JOB_TABLES_MISSING, refused(() -> db.owner));
    }

    @Test
    void aMissingRightIsNamed() {
        Pg db = Pg.migrated();
        JobSchemaException e = assertThrows(JobSchemaException.class,
                () -> JobSchema.verify(db.appUser("select")));
        assertEquals(JobCode.JOB_PRIVILEGES_MISSING, e.code());
        assertTrue(e.getMessage().contains("job_lease"), e.getMessage());
        assertTrue(e.getMessage().contains("UPDATE"), e.getMessage());
    }

    @Test
    void aNewerVersionIsRefused() {
        Pg db = Pg.migrated();
        db.exec("insert into job_schema_version (version) values (2)");
        assertEquals(JobCode.JOB_VERSION_NEWER, refused(() -> db.owner));
    }

    @Test
    void anEmptiedVersionTableIsUnknown() {
        Pg db = Pg.migrated();
        db.exec("delete from job_schema_version");
        assertEquals(JobCode.JOB_VERSION_UNKNOWN, refused(() -> db.owner));
    }

    @Test
    void aDroppedTableIsIncomplete() {
        Pg db = Pg.migrated();
        db.exec("drop table job_lease");
        assertEquals(JobCode.JOB_TABLES_INCOMPLETE, refused(() -> db.owner));
    }

    @Test
    void anUnreachableDatabaseCouldNotBeCheckedAndIsNotNamed() {
        PGSimpleDataSource nowhere = new PGSimpleDataSource();
        nowhere.setURL("jdbc:postgresql://127.0.0.1:1/none?connectTimeout=2");
        nowhere.setUser("nobody");
        JobSchemaException e = assertThrows(JobSchemaException.class, () -> JobSchema.verify(nowhere));
        assertEquals(JobCode.JOB_CHECK_FAILED, e.code());
        assertFalse(e.getMessage().contains("127.0.0.1") || e.getMessage().contains("nobody"), e.getMessage());
    }
}
