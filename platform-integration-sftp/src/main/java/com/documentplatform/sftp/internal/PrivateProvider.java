package com.documentplatform.sftp.internal;

/**
 * Keeps Bouncy Castle (which MINA SSHD needs for Ed25519 keys on Java 21) a private provider of the SSH code. By
 * default MINA SSHD adds it to the JVM's security providers the first time its security utilities load, which changes
 * what every other part of the app (TLS, encryption, the app's own code) gets from the JDK. MINA SSHD reads this
 * setting once, when it first loads, so every class of this module that touches MINA SSHD calls {@link #keep()} first.
 * An app that set the property itself keeps its own value.
 */
final class PrivateProvider {

    static final String PROPERTY = "org.apache.sshd.security.provider.BC.useNamed";

    static {
        if (System.getProperty(PROPERTY) == null) System.setProperty(PROPERTY, "false");
    }

    private PrivateProvider() {
    }

    /** Loads this class, which sets the property; nothing else. */
    static void keep() {
        // The static initializer does the work.
    }
}
