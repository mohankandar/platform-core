-- platform-jobs schema, version 1 (docs/design/jobs.md).
--
-- Each app runs these files in its own schema step, as a separate Flyway run with the location
-- classpath:db/platform/jobs and the history table job_schema_history. The app never runs DDL at startup:
-- JobSchema.verify checks job_schema_version. At runtime the app's database user needs SELECT, INSERT, UPDATE on
-- job_lease (no DELETE: a job's row stays when the job is removed) and SELECT on job_schema_version.
--
-- What is stored: one row per one-instance job: who holds it, until when, when it is next due, and how its last run
-- ended (an outcome and a code name). Never work content.

create table job_schema_version (
    version      integer     primary key,
    installed_at timestamptz not null default now()
);

insert into job_schema_version (version) values (1);

create table job_lease (
    name          text        primary key check (name ~ '^[a-z0-9.-]{1,64}$'),
    holder        text        check (holder ~ '^[A-Za-z0-9._:-]{1,128}$'),
    fence         bigint      not null default 0,
    lease_until   timestamptz,
    next_due      timestamptz not null,
    last_started  timestamptz,
    last_finished timestamptz,
    last_outcome  text        check (last_outcome in ('OK', 'FAILED', 'LEASE_LOST', 'SKIPPED_GATE')),
    last_code     text        check (last_code ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    check ((holder is null) = (lease_until is null))
);
