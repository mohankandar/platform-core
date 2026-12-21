package com.documentplatform.syslog.spring;

import com.documentplatform.notifications.secret.Secret;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.ClientCertificate;
import com.documentplatform.outbound.Installation;
import com.documentplatform.syslog.Destination;
import com.documentplatform.syslog.Facility;
import com.documentplatform.syslog.Framing;
import com.documentplatform.syslog.SyslogException;
import com.documentplatform.syslog.SyslogSettings;
import com.documentplatform.syslog.Transport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** {@code platform.syslog.*} to {@link SyslogSettings}, every problem listed by the setting's name, never a value. */
final class SyslogSettingsReader {

    private final SyslogProperties p;
    private final Installation installation;
    private final SecretResolver secrets;
    private final List<String> problems = new ArrayList<>();

    private SyslogSettingsReader(SyslogProperties p, Installation installation, SecretResolver secrets) {
        this.p = p;
        this.installation = installation;
        this.secrets = secrets;
    }

    /** @throws SyslogConfigException listing every problem */
    static SyslogSettings read(SyslogProperties p, Installation installation, SecretResolver secrets) {
        return new SyslogSettingsReader(p, installation, secrets).read();
    }

    private SyslogSettings read() {
        String pre = SyslogProperties.PREFIX + ".";
        if (installation == null) {
            problems.add("platform.outbound.installation is not set (syslog needs the installation's rules: "
                    + "hosted or on premises, internal addresses, private CA)");
        }
        if (p.getAppName() == null || p.getAppName().isBlank()) problems.add(pre + "app-name is missing");
        Facility facility = null;
        try {
            facility = Facility.named(p.getFacility());
        } catch (SyslogException e) {
            problems.add(pre + "facility is not a syslog facility (kern … local7)");
        }
        if (p.getDestinations().isEmpty()) problems.add(pre + "destinations has none");
        if (p.getDestinations().size() > SyslogSettings.MAX_DESTINATIONS) {
            problems.add(pre + "destinations has more than " + SyslogSettings.MAX_DESTINATIONS);
        }
        List<Destination> destinations = new ArrayList<>();
        for (Map.Entry<String, SyslogProperties.DestinationProperties> e : p.getDestinations().entrySet()) {
            destination(e.getKey(), e.getValue()).ifPresent(destinations::add);
        }
        if (!problems.isEmpty()) throw new SyslogConfigException(problems);
        try {
            SyslogSettings s = SyslogSettings.of(p.getAppName(), installation, destinations).withFacility(facility);
            if (p.getHostname() != null) s = s.withHostname(p.getHostname());
            if (p.getSdId() != null) s = s.withSdId(p.getSdId());
            return s;
        } catch (SyslogException e) {
            throw new SyslogConfigException(List.of(pre + e.what() + " is not valid"));
        }
    }

    private Optional<Destination> destination(String name, SyslogProperties.DestinationProperties d) {
        String pre = SyslogProperties.PREFIX + ".destinations." + name + ".";
        int before = problems.size();
        Transport transport = named(Transport.class, d.getTransport(), pre + "transport", "TLS, TCP or UDP");
        Framing framing = named(Framing.class, d.getFraming(), pre + "framing", "OCTET_COUNTING or LF");
        if (d.getHost() == null || d.getHost().isBlank()) problems.add(pre + "host is missing");
        if (transport != null && transport.plain() && installation != null && installation.hosted()) {
            problems.add(pre + "transport " + transport + " is not allowed on the hosted service (TLS only)");
        } else if (transport != null && transport.plain() && !d.isAllowPlain()) {
            problems.add(pre + "transport " + transport + " needs allow-plain=true (on premises only)");
        }
        ClientCertificate cert = clientCertificate(pre + "client-certificate.", d.getClientCertificate());
        if (problems.size() > before) return Optional.empty();
        try {
            int port = d.getPort() != null ? d.getPort() : transport.defaultPort();
            return Optional.of(Destination.of(name, d.getHost().trim(), port, transport).withFraming(framing)
                    .withAllowPlain(d.isAllowPlain()).withClientCertificate(cert)
                    .withBufferEvents(d.getBuffer().getEvents()).withConnectTimeout(d.getConnectTimeout())
                    .withWriteTimeout(d.getWriteTimeout()).withDrainOnStop(d.getDrainOnStop())
                    .withReconnect(d.getReconnectMin(), d.getReconnectMax()).withRequired(d.isRequired()));
        } catch (SyslogException e) {
            String what = e.what().startsWith(name + ".") ? e.what().substring(name.length() + 1) : e.what();
            problems.add(what.equals("destination name")
                    ? SyslogProperties.PREFIX + ".destinations." + name + " is not a name of a-z, 0-9 and -"
                    : pre + what + " is not valid");
            return Optional.empty();
        }
    }

    private ClientCertificate clientCertificate(String pre, SyslogProperties.ClientCertificate c) {
        if (c == null || c.getKeystore() == null) return null;
        if (c.getPasswordSecret() == null) {
            problems.add(pre + "password-secret is missing");
            return null;
        }
        if (secrets == null) {
            problems.add("the app's SecretResolver bean is missing (" + pre + "password-secret is read through it)");
            return null;
        }
        Path file = Path.of(c.getKeystore());
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            problems.add(pre + "keystore cannot be read");
            return null;
        }
        Optional<Secret> password;
        try {
            password = secrets.resolve(SecretRef.of(c.getPasswordSecret()));
        } catch (RuntimeException e) {
            problems.add(pre + "password-secret could not be read (the secret store is not reachable)");
            return null;
        }
        if (password.isEmpty()) {
            problems.add(pre + "password-secret names no secret in the secret store");
            return null;
        }
        char[] pass = password.get().reveal().toCharArray();
        try {
            KeyStore ks = KeyStore.getInstance(file.toFile(), pass);
            String alias = c.getAlias() != null ? c.getAlias() : onlyKeyAlias(ks);
            Key key = alias == null ? null : ks.getKey(alias, pass);
            Certificate[] chain = alias == null ? null : ks.getCertificateChain(alias);
            if (!(key instanceof PrivateKey pk) || chain == null || chain.length == 0) {
                problems.add(pre + "alias names no key entry in the keystore");
                return null;
            }
            return ClientCertificate.of(pk, Arrays.stream(chain).map(x -> (X509Certificate) x).toList());
        } catch (Exception e) {
            problems.add(pre + "keystore could not be opened with the password (wrong password or not a keystore)");
            return null;
        } finally {
            Arrays.fill(pass, '\0');
        }
    }

    private static String onlyKeyAlias(KeyStore ks) throws Exception {
        String found = null;
        for (String a : java.util.Collections.list(ks.aliases())) {
            if (ks.isKeyEntry(a)) {
                if (found != null) return null;
                found = a;
            }
        }
        return found;
    }

    private <E extends Enum<E>> E named(Class<E> type, String value, String setting, String allowed) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            problems.add(setting + " is not " + allowed);
            return null;
        }
    }
}
