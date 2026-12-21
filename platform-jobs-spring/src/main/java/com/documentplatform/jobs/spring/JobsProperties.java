package com.documentplatform.jobs.spring;

import com.documentplatform.jobs.Job;
import com.documentplatform.jobs.JobCode;
import com.documentplatform.jobs.JobException;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * {@code platform.jobs.*}. A job's own settings sit under {@code platform.jobs.jobs[<name>]} (brackets, as job names
 * have dots): {@code enabled}, {@code every}.
 */
@ConfigurationProperties(prefix = JobsProperties.PREFIX)
public class JobsProperties {

    public static final String PREFIX = "platform.jobs";
    private static final Pattern INSTANCE = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    /** Runs the app's jobs; false starts none (an instance kept for requests only). */
    private boolean enabled = true;
    /** This instance's name in the lease rows; default: the host name and the process ID. Never a secret. */
    private String instanceId;
    /** How long a claim holds before another instance may take it over (1 second to 1 hour). */
    private Duration lease = Duration.ofMinutes(5);
    /** How long a running job may finish when the app stops (0 to 10 minutes). */
    private Duration stopGrace = Duration.ofSeconds(10);
    /** How long the work gate keeps each answer (0 to 10 minutes). */
    private Duration gateCache = Duration.ofSeconds(30);
    /** Per job, by its name. */
    private Map<String, PerJob> jobs = new LinkedHashMap<>();

    public static class PerJob {
        /** False switches the job off on this instance. */
        private boolean enabled = true;
        /** Another interval than the job's own (1 second to 7 days). */
        private Duration every;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getEvery() {
            return every;
        }

        public void setEvery(Duration every) {
            this.every = every;
        }
    }

    /**
     * Every problem with these settings and the app's jobs, by setting name, never a value.
     *
     * @throws JobException {@link JobCode#JOB_SETTINGS_INVALID} listing them
     */
    void check(Collection<? extends Job> appJobs) {
        List<String> problems = new ArrayList<>();
        if (instanceId != null && !INSTANCE.matcher(instanceId).matches()) {
            problems.add(PREFIX + ".instance-id: 1 to 128 letters, digits, dots, colons, underscores and dashes");
        }
        if (lease == null || lease.compareTo(Duration.ofSeconds(1)) < 0 || lease.compareTo(Duration.ofHours(1)) > 0) {
            problems.add(PREFIX + ".lease: 1 second to 1 hour");
        }
        if (stopGrace == null || stopGrace.isNegative() || stopGrace.compareTo(Duration.ofMinutes(10)) > 0) {
            problems.add(PREFIX + ".stop-grace: 0 to 10 minutes");
        }
        if (gateCache == null || gateCache.isNegative() || gateCache.compareTo(Duration.ofMinutes(10)) > 0) {
            problems.add(PREFIX + ".gate-cache: 0 to 10 minutes");
        }
        Set<String> names = appJobs.stream().map(Job::name).collect(Collectors.toSet());
        for (Map.Entry<String, PerJob> e : jobs.entrySet()) {
            String at = PREFIX + ".jobs." + e.getKey();
            if (!names.contains(e.getKey())) {
                problems.add(at + ": the app has no job of that name");
                continue;
            }
            Duration every = e.getValue().getEvery();
            if (every != null && (every.compareTo(Duration.ofSeconds(1)) < 0 || every.compareTo(Duration.ofDays(7)) > 0)) {
                problems.add(at + ".every: 1 second to 7 days");
            }
        }
        if (!problems.isEmpty()) {
            throw new JobException(JobCode.JOB_SETTINGS_INVALID, String.join("; ", problems));
        }
    }

    /** The instance ID to use: the setting, or the host name and process ID. */
    String instanceIdOrDefault() {
        if (instanceId != null) return instanceId;
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "instance";
        }
        host = host.replaceAll("[^A-Za-z0-9._-]", "-");
        if (host.isEmpty()) host = "instance";
        if (host.length() > 100) host = host.substring(0, 100);
        return host + "-" + ProcessHandle.current().pid();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }

    public Duration getLease() {
        return lease;
    }

    public void setLease(Duration lease) {
        this.lease = lease;
    }

    public Duration getStopGrace() {
        return stopGrace;
    }

    public void setStopGrace(Duration stopGrace) {
        this.stopGrace = stopGrace;
    }

    public Duration getGateCache() {
        return gateCache;
    }

    public void setGateCache(Duration gateCache) {
        this.gateCache = gateCache;
    }

    public Map<String, PerJob> getJobs() {
        return jobs;
    }

    public void setJobs(Map<String, PerJob> jobs) {
        this.jobs = jobs;
    }
}
