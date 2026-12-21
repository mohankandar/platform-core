package com.documentplatform.sftp.internal;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.common.NamedResource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/** The client offers no SHA-1, DSA, CBC, RC4, 3DES, Blowfish, MD5 or "none", and keeps the current algorithms. */
class AlgorithmsTest {

    static List<String> names(List<? extends NamedResource> l) {
        return l.stream().map(f -> f.getName().toLowerCase(Locale.ROOT)).toList();
    }

    @Test
    void nothingWeakIsOfferedAndTheCurrentAlgorithmsStay() {
        SshClient c = Algorithms.client();
        List<String> kex = names(c.getKeyExchangeFactories());
        List<String> sig = names(c.getSignatureFactories());
        List<String> ciphers = names(c.getCipherFactories());
        List<String> macs = names(c.getMacFactories());
        assertTrue(kex.stream().noneMatch(n -> n.endsWith("-sha1") || n.contains("group1-")), kex.toString());
        assertTrue(sig.stream().noneMatch(n -> n.equals("ssh-rsa") || n.contains("dss")), sig.toString());
        assertTrue(ciphers.stream().noneMatch(n -> n.endsWith("-cbc") || n.contains("arcfour") || n.contains("3des")
                || n.contains("blowfish") || n.equals("none")), ciphers.toString());
        assertTrue(macs.stream().noneMatch(n -> n.contains("sha1") || n.contains("md5")), macs.toString());
        assertTrue(kex.stream().anyMatch(n -> n.startsWith("curve25519-sha256")), kex.toString());
        assertTrue(sig.containsAll(List.of("ssh-ed25519", "rsa-sha2-512", "rsa-sha2-256", "ecdsa-sha2-nistp256")),
                sig.toString());
        assertTrue(ciphers.stream().anyMatch(n -> n.contains("gcm") || n.contains("ctr")), ciphers.toString());
        assertTrue(macs.stream().anyMatch(n -> n.contains("sha2-256")), macs.toString());
    }
}
