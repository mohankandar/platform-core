package com.documentplatform.syslog.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code platform.syslog.*}: security events out to the installation's collectors. */
@ConfigurationProperties(SyslogProperties.PREFIX)
public class SyslogProperties {

    public static final String PREFIX = "platform.syslog";

    private boolean enabled;
    private String appName;
    private String hostname;
    private String facility = "local0";
    private String sdId;
    private Map<String, DestinationProperties> destinations = new LinkedHashMap<>();
    private Send send = new Send();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getAppName() {
        return appName;
    }

    public void setAppName(String appName) {
        this.appName = appName;
    }

    public String getHostname() {
        return hostname;
    }

    public void setHostname(String hostname) {
        this.hostname = hostname;
    }

    public String getFacility() {
        return facility;
    }

    public void setFacility(String facility) {
        this.facility = facility;
    }

    public String getSdId() {
        return sdId;
    }

    public void setSdId(String sdId) {
        this.sdId = sdId;
    }

    public Map<String, DestinationProperties> getDestinations() {
        return destinations;
    }

    public void setDestinations(Map<String, DestinationProperties> destinations) {
        this.destinations = destinations;
    }

    public Send getSend() {
        return send;
    }

    public void setSend(Send send) {
        this.send = send;
    }

    /** What platform-core sends on its own; each off by default. */
    public static class Send {
        private boolean checkChanges;
        private boolean failures;

        public boolean isCheckChanges() {
            return checkChanges;
        }

        public void setCheckChanges(boolean checkChanges) {
            this.checkChanges = checkChanges;
        }

        public boolean isFailures() {
            return failures;
        }

        public void setFailures(boolean failures) {
            this.failures = failures;
        }
    }

    /** {@code platform.syslog.destinations.<name>.*}. */
    public static class DestinationProperties {
        private String host;
        private Integer port;
        private String transport = "TLS";
        private boolean allowPlain;
        private String framing = "OCTET_COUNTING";
        private ClientCertificate clientCertificate = new ClientCertificate();
        private Buffer buffer = new Buffer();
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration writeTimeout = Duration.ofSeconds(10);
        private Duration drainOnStop = Duration.ofSeconds(5);
        private Duration reconnectMin = Duration.ofSeconds(1);
        private Duration reconnectMax = Duration.ofSeconds(60);
        private boolean required;

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public Integer getPort() {
            return port;
        }

        public void setPort(Integer port) {
            this.port = port;
        }

        public String getTransport() {
            return transport;
        }

        public void setTransport(String transport) {
            this.transport = transport;
        }

        public boolean isAllowPlain() {
            return allowPlain;
        }

        public void setAllowPlain(boolean allowPlain) {
            this.allowPlain = allowPlain;
        }

        public String getFraming() {
            return framing;
        }

        public void setFraming(String framing) {
            this.framing = framing;
        }

        public ClientCertificate getClientCertificate() {
            return clientCertificate;
        }

        public void setClientCertificate(ClientCertificate clientCertificate) {
            this.clientCertificate = clientCertificate;
        }

        public Buffer getBuffer() {
            return buffer;
        }

        public void setBuffer(Buffer buffer) {
            this.buffer = buffer;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getWriteTimeout() {
            return writeTimeout;
        }

        public void setWriteTimeout(Duration writeTimeout) {
            this.writeTimeout = writeTimeout;
        }

        public Duration getDrainOnStop() {
            return drainOnStop;
        }

        public void setDrainOnStop(Duration drainOnStop) {
            this.drainOnStop = drainOnStop;
        }

        public Duration getReconnectMin() {
            return reconnectMin;
        }

        public void setReconnectMin(Duration reconnectMin) {
            this.reconnectMin = reconnectMin;
        }

        public Duration getReconnectMax() {
            return reconnectMax;
        }

        public void setReconnectMax(Duration reconnectMax) {
            this.reconnectMax = reconnectMax;
        }

        public boolean isRequired() {
            return required;
        }

        public void setRequired(boolean required) {
            this.required = required;
        }
    }

    /** A keystore entry presented to collectors that require a client certificate; the password by reference. */
    public static class ClientCertificate {
        private String keystore;
        private String passwordSecret;
        private String alias;

        public String getKeystore() {
            return keystore;
        }

        public void setKeystore(String keystore) {
            this.keystore = keystore;
        }

        public String getPasswordSecret() {
            return passwordSecret;
        }

        public void setPasswordSecret(String passwordSecret) {
            this.passwordSecret = passwordSecret;
        }

        public String getAlias() {
            return alias;
        }

        public void setAlias(String alias) {
            this.alias = alias;
        }
    }

    /** The destination's buffer. */
    public static class Buffer {
        private int events = 10_000;

        public int getEvents() {
            return events;
        }

        public void setEvents(int events) {
            this.events = events;
        }
    }
}
