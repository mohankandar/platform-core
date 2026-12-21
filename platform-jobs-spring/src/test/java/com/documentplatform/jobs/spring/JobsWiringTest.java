package com.documentplatform.jobs.spring;

import com.documentplatform.eraselog.EraseGuard;
import com.documentplatform.eraselog.EraseLog;
import com.documentplatform.eraselog.testkit.InMemoryEraseLogStore;
import com.documentplatform.eraselog.testkit.InMemoryErasePosition;
import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobException;
import com.documentplatform.jobs.JobLeases;
import com.documentplatform.jobs.JobRunner;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.jobs.jdbc.JobSchemaException;
import com.documentplatform.jobs.testkit.InMemoryJobLeases;
import com.documentplatform.jobs.testkit.ManualGate;
import com.documentplatform.jobs.testkit.RecordingJob;
import com.documentplatform.licensing.ClockGuard;
import com.documentplatform.licensing.LicenceKind;
import com.documentplatform.licensing.LicenceService;
import com.documentplatform.licensing.LicenceVerifier;
import com.documentplatform.licensing.inmemory.InMemoryLastSeenStore;
import com.documentplatform.licensing.inmemory.InMemoryLicenceStore;
import com.documentplatform.licensing.inmemory.InMemoryUsageLedger;
import com.documentplatform.licensing.inmemory.TestLicences;
import com.documentplatform.monitoring.DependencyCheck;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class JobsWiringTest {

    private static final Duration HOUR = Duration.ofHours(1);

    private final ApplicationContextRunner run = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JobsAutoConfiguration.class))
            .withPropertyValues("platform.jobs.instance-id=instance-a");

    @Test
    void withoutJobsNothingIsNeeded() {
        run.run(c -> {
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(JobRunner.class).jobs()).isEmpty();
        });
    }

    @Test
    void offWhenDisabled() {
        run.withPropertyValues("platform.jobs.enabled=false")
                .withBean("purge", Job.class, () -> RecordingJob.oneInstance("purge", HOUR))
                .run(c -> {
                    assertThat(c).hasNotFailed();
                    assertThat(c).doesNotHaveBean(JobRunner.class);
                });
    }

    @Test
    void aOneInstanceJobRunsOnTheAppsLeaseStoreOnceStarted() {
        RecordingJob job = RecordingJob.oneInstance("purge", Duration.ofSeconds(1));
        InMemoryJobLeases leases = new InMemoryJobLeases();
        run.withBean(JobLeases.class, () -> leases)
                .withBean("purge", Job.class, () -> job)
                .run(c -> {
                    assertThat(c).hasNotFailed();
                    assertThat(job.awaitStart(Duration.ofSeconds(5))).isTrue();
                    assertThat(leases.read("purge")).isPresent();
                });
    }

    @Test
    void aOneInstanceJobOnPostgresChecksTheTablesFirst() {
        Pg db = Pg.migrated();
        RecordingJob job = RecordingJob.oneInstance("purge", Duration.ofSeconds(1));
        run.withBean(DataSource.class, () -> db.appUser("select, insert, update"))
                .withBean("purge", Job.class, () -> job)
                .run(c -> {
                    assertThat(c).hasNotFailed();
                    assertThat(job.awaitStart(Duration.ofSeconds(5))).isTrue();
                });
    }

    @Test
    void missingTablesStopTheStartWithTheirCode() {
        Pg db = Pg.empty();
        run.withBean(DataSource.class, () -> db.owner)
                .withBean("purge", Job.class, () -> RecordingJob.oneInstance("purge", HOUR))
                .run(c -> {
                    assertThat(c).hasFailed();
                    assertThat(c.getStartupFailure()).hasRootCauseInstanceOf(JobSchemaException.class);
                    FailureAnalysis a = new JobsFailureAnalyzer().analyze(c.getStartupFailure());
                    assertThat(a).isNotNull();
                    assertThat(a.getDescription()).contains("JOB_TABLES_MISSING").contains("db/platform/jobs");
                });
    }

    @Test
    void noTablesAreNeededWhenNoJobIsOneInstance() {
        Pg db = Pg.empty();
        RecordingJob job = RecordingJob.everyInstance("recheck", Duration.ofSeconds(1));
        run.withBean(DataSource.class, () -> db.owner)
                .withBean("recheck", Job.class, () -> job)
                .run(c -> {
                    assertThat(c).hasNotFailed();
                    assertThat(job.awaitStart(Duration.ofSeconds(5))).isTrue();
                });
    }

    @Test
    void aOneInstanceJobWithoutAStoreIsASettingsProblem() {
        run.withBean("purge", Job.class, () -> RecordingJob.oneInstance("purge", HOUR))
                .run(c -> {
                    assertThat(c).hasFailed();
                    JobException e = root(c.getStartupFailure(), JobException.class);
                    assertThat(e.code()).isEqualTo(JobCode.JOB_SETTINGS_INVALID);
                    assertThat(e.getMessage()).contains("DataSource").contains("purge");
                });
    }

    @Test
    void everySettingProblemIsListedByName() {
        run.withPropertyValues("platform.jobs.instance-id=with space", "platform.jobs.lease=0s",
                        "platform.jobs.stop-grace=11m", "platform.jobs.gate-cache=20m",
                        "platform.jobs.jobs.not-a-job.every=1m", "platform.jobs.jobs.purge.every=0s")
                .withBean(JobLeases.class, InMemoryJobLeases::new)
                .withBean("purge", Job.class, () -> RecordingJob.oneInstance("purge", HOUR))
                .run(c -> {
                    assertThat(c).hasFailed();
                    JobException e = root(c.getStartupFailure(), JobException.class);
                    assertThat(e.code()).isEqualTo(JobCode.JOB_SETTINGS_INVALID);
                    assertThat(e.getMessage()).contains("platform.jobs.instance-id", "platform.jobs.lease",
                            "platform.jobs.stop-grace", "platform.jobs.gate-cache",
                            "platform.jobs.jobs.not-a-job", "platform.jobs.jobs.purge.every");
                    FailureAnalysis a = new JobsFailureAnalyzer().analyze(c.getStartupFailure());
                    assertThat(a.getDescription()).contains("JOB_SETTINGS_INVALID");
                    assertThat(a.getAction()).contains("docs/install/jobs.md");
                });
    }

    @Test
    void aJobCanBeSwitchedOffOrGivenAnotherInterval() {
        run.withPropertyValues("platform.jobs.jobs.purge.enabled=false", "platform.jobs.jobs.notices.every=2h")
                .withBean(JobLeases.class, InMemoryJobLeases::new)
                .withBean("purge", Job.class, () -> RecordingJob.oneInstance("purge", HOUR))
                .withBean("notices", Job.class, () -> RecordingJob.oneInstance("notices", HOUR))
                .run(c -> {
                    JobRunner r = c.getBean(JobRunner.class);
                    assertThat(r.jobs()).extracting(Job::name).containsExactly("notices");
                    assertThat(r.every("notices")).isEqualTo(Duration.ofHours(2));
                });
    }

    @Test
    void theGateHasTheEraseGuardTheLicenceAndTheAppsConditions() {
        EraseGuard guard = new EraseGuard(new EraseLog(new InMemoryEraseLogStore(), Clock.systemUTC()),
                new InMemoryErasePosition(), Clock.systemUTC());
        ManualGate own = new ManualGate("intake-paused");
        run.withPropertyValues("platform.jobs.gate-cache=0s")
                .withBean(EraseGuard.class, () -> guard)
                .withBean(LicenceService.class, JobsWiringTest::licence)
                .withBean("own", WorkGate.Condition.class, () -> own)
                .run(c -> {
                    WorkGate gate = c.getBean(WorkGate.class);
                    assertThat(gate.conditions()).containsExactlyInAnyOrder("erase-log", "licence", "intake-paused");
                    WorkGate.Decision before = gate.only(Set.of("erase-log")).check();
                    assertThat(before.open()).as("a guard not checked yet takes no work").isFalse();
                    guard.checkAtStartup();
                    assertThat(gate.check().open()).isTrue();
                });
    }

    @Test
    void aLicencePastItsGraceClosesTheGateByItsState() {
        run.withPropertyValues("platform.jobs.gate-cache=0s")
                .withBean(LicenceService.class, JobsWiringTest::expiredLicence)
                .run(c -> {
                    WorkGate.Decision d = c.getBean(WorkGate.class).check();
                    assertThat(d.open()).isFalse();
                    assertThat(d.condition()).isEqualTo("licence");
                    assertThat(d.reason()).isEqualTo("EXPIRED_GRACE_OVER");
                });
    }

    @Test
    void theAppsOwnGateReplacesOurs() {
        run.withBean(WorkGate.class, () -> WorkGate.OPEN)
                .withBean(EraseGuard.class, () -> new EraseGuard(new EraseLog(new InMemoryEraseLogStore(),
                        Clock.systemUTC()), new InMemoryErasePosition(), Clock.systemUTC()))
                .run(c -> assertThat(c.getBean(WorkGate.class).conditions()).isEmpty());
    }

    @Test
    void oneMonitoringCheckPerJob() {
        run.withBean(JobLeases.class, InMemoryJobLeases::new)
                .withPropertyValues("platform.jobs.jobs.purge.enabled=false")
                .withBean("purge", Job.class, () -> RecordingJob.oneInstance("purge", HOUR))
                .withBean("notices", Job.class, () -> RecordingJob.oneInstance("notices", HOUR))
                .run(c -> {
                    Map<String, DependencyCheck> checks = c.getBeansOfType(DependencyCheck.class);
                    assertThat(checks).containsKeys("jobCheck.purge", "jobCheck.notices");
                    assertThat(checks.get("jobCheck.notices").name()).isEqualTo("job:notices");
                    assertThat(checks.get("jobCheck.notices").requiredAtStartup()).isFalse();
                    assertThat(checks.get("jobCheck.purge").check().details().get("lastOutcome")).isEqualTo("switched off");
                });
    }

    @Test
    void runsAreCountedAndTimed() {
        RecordingJob job = RecordingJob.everyInstance("recheck", Duration.ofSeconds(1));
        run.withBean("recheck", Job.class, () -> job)
                .run(c -> {
                    SimpleMeterRegistry registry = new SimpleMeterRegistry();
                    c.getBean(JobMeters.class).bindTo(registry);
                    assertThat(job.awaitStart(Duration.ofSeconds(5))).isTrue();
                    long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                    while (registry.find("platform.job.runs").counter() == null && System.nanoTime() < until) {
                        Thread.sleep(50);
                    }
                    assertThat(registry.get("platform.job.runs").tags("job", "recheck", "outcome", "OK").counter()
                            .count()).isGreaterThanOrEqualTo(1);
                    assertThat(registry.get("platform.job.duration").tags("job", "recheck").timer().count())
                            .isGreaterThanOrEqualTo(1);
                    assertThat(c.getBean(JobMeters.class)).isInstanceOf(MeterBinder.class);
                });
    }

    private static LicenceService licence() {
        return licenceUntil(LocalDate.now(ZoneOffset.UTC).plusYears(1));
    }

    private static LicenceService expiredLicence() {
        return licenceUntil(LocalDate.now(ZoneOffset.UTC).minusDays(60));
    }

    private static LicenceService licenceUntil(LocalDate expires) {
        TestLicences licences = new TestLicences();
        LicenceService s = new LicenceService(new InMemoryLicenceStore(), new LicenceVerifier(licences.trustedKeys()),
                new ClockGuard(Clock.systemUTC(), new InMemoryLastSeenStore()), new InMemoryUsageLedger(),
                TestLicences.PRODUCT, null);
        s.store(licences.sign(licences.subscription(LicenceKind.PRODUCTION, expires.minusYears(2), expires)));
        return s;
    }

    private static <T extends Throwable> T root(Throwable t, Class<T> type) {
        for (Throwable x = t; x != null; x = x.getCause()) {
            if (type.isInstance(x)) return type.cast(x);
        }
        throw new AssertionError("no " + type.getSimpleName() + " in " + t);
    }

}
