package com.documentplatform.syslog;

/** How messages reach a collector. Only {@link #TLS} is allowed everywhere; the plain ones only on premises. */
public enum Transport {
    /** RFC 5425: TLS 1.2 or 1.3, octet counting, port 6514 by default. */
    TLS(6514),
    /** RFC 6587: plain TCP, octet counting or line feed, port 601 by default. */
    TCP(601),
    /** RFC 5426: one message per datagram, port 514 by default. No delivery signal at all. */
    UDP(514);

    private final int defaultPort;

    Transport(int defaultPort) {
        this.defaultPort = defaultPort;
    }

    public int defaultPort() {
        return defaultPort;
    }

    public boolean plain() {
        return this != TLS;
    }
}
