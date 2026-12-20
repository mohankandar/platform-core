package com.documentplatform.syslog;

import com.documentplatform.outbound.Installation;

import java.net.InetAddress;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The settings of syslog out.
 *
 * @param appName      RFC 5424 APP-NAME: printable ASCII without spaces, 1 to 48
 * @param hostname     RFC 5424 HOSTNAME: printable ASCII without spaces, 1 to 255
 * @param facility     the facility of every message
 * @param sdId         the structured-data ID of the event's params, {@code name@number} (a private enterprise number)
 * @param installation the installation's rules (hosted or on premises, internal addresses, private CA)
 * @param destinations up to four collectors, names unique
 */
public record SyslogSettings(String appName, String hostname, Facility facility, String sdId,
                             Installation installation, List<Destination> destinations) {

    /** 32473 is the private enterprise number reserved for examples (RFC 5612); an installation may set its own. */
    public static final String DEFAULT_SD_ID = "platform@32473";
    public static final int MAX_DESTINATIONS = 4;

    static final Pattern APP_NAME = Pattern.compile("[!-~]{1,48}");
    static final Pattern HOSTNAME = Pattern.compile("[!-~]{1,255}");
    static final Pattern SD_ID = Pattern.compile("(?=.{3,32}$)[A-Za-z0-9._-]+@[0-9]+(\\.[0-9]+)*");

    public SyslogSettings {
        if (appName == null || !APP_NAME.matcher(appName).matches()) invalid("app-name");
        if (hostname == null || !HOSTNAME.matcher(hostname).matches()) invalid("hostname");
        if (facility == null) invalid("facility");
        if (sdId == null || !SD_ID.matcher(sdId).matches()) invalid("sd-id");
        Objects.requireNonNull(installation, "installation");
        destinations = destinations == null ? List.of() : List.copyOf(destinations);
        if (destinations.size() > MAX_DESTINATIONS) invalid("destinations");
        Set<String> names = new HashSet<>();
        for (Destination d : destinations) if (!names.add(d.name())) invalid("destinations." + d.name());
    }

    /** With this machine's name, facility local0 and the default structured-data ID. */
    public static SyslogSettings of(String appName, Installation installation, List<Destination> destinations) {
        return new SyslogSettings(appName, machineName(), Facility.LOCAL0, DEFAULT_SD_ID, installation, destinations);
    }

    public SyslogSettings withHostname(String h) {
        return new SyslogSettings(appName, h, facility, sdId, installation, destinations);
    }

    public SyslogSettings withFacility(Facility f) {
        return new SyslogSettings(appName, hostname, f, sdId, installation, destinations);
    }

    public SyslogSettings withSdId(String id) {
        return new SyslogSettings(appName, hostname, facility, id, installation, destinations);
    }

    static String machineName() {
        try {
            String n = InetAddress.getLocalHost().getHostName();
            if (n != null && HOSTNAME.matcher(n).matches()) return n;
        } catch (Exception e) {
            // the RFC's NILVALUE below
        }
        return "-";
    }

    private static void invalid(String what) {
        throw new SyslogException(SyslogCode.SYSLOG_SETTINGS_INVALID, what);
    }
}
