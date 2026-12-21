package com.documentplatform.jobs;

import com.documentplatform.errors.PlatformCode;

/** The job helpers' codes. Texts in {@code JobCode.codes.properties}; never work content, only names and codes. */
public enum JobCode implements PlatformCode {
    /** A run threw; the job's own code alongside when it has one. */
    JOB_FAILED,
    /** The lease could not be renewed, or another instance took it over, while the job ran. */
    JOB_LEASE_LOST,
    /** No run finished within three times the job's interval after it was due. */
    JOB_OVERDUE,
    /** The lease table could not be read or written. */
    JOB_STORE_FAILED,
    /** A condition closed the work gate. */
    JOB_GATE_CLOSED,
    /** The work gate opened again. */
    JOB_GATE_OPEN,
    /** A job's or a condition's name is not of its form, or two share it. */
    JOB_NAME_INVALID,
    /** The job settings are wrong; every problem is listed by the setting's name. */
    JOB_SETTINGS_INVALID,
    /** None of the job tables exist: the schema step was never run. */
    JOB_TABLES_MISSING,
    /** The job tables exist but their version cannot be read. */
    JOB_VERSION_UNKNOWN,
    /** The job tables are older than the code. */
    JOB_VERSION_OLDER,
    /** The job tables are newer than the code. */
    JOB_VERSION_NEWER,
    /** The version is right but a job table is missing. */
    JOB_TABLES_INCOMPLETE,
    /** The app's database user lacks a right on a job table. */
    JOB_PRIVILEGES_MISSING,
    /** The job tables could not be checked (the database could not be reached or refused the check). */
    JOB_CHECK_FAILED
}
