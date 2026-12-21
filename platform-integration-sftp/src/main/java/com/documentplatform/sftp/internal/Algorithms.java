package com.documentplatform.sftp.internal;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.common.NamedResource;

import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * The algorithms an SFTP connection may use: MINA SSHD's defaults without anything weak. No SHA-1 in key exchange,
 * host key signatures or MACs, no DSA, no CBC, RC4, 3DES or Blowfish ciphers, no "none". A server that offers only
 * those is refused ({@code INT_SFTP_NO_SHARED_ALGORITHM}).
 */
final class Algorithms {

    static {
        PrivateProvider.keep();
    }

    private Algorithms() {
    }

    /** A new client with MINA SSHD's defaults, restricted to the allowed algorithms. */
    static SshClient client() {
        SshClient c = org.apache.sshd.client.ClientBuilder.builder().build();
        restrict(c);
        return c;
    }

    private static void restrict(SshClient c) {
        c.setKeyExchangeFactories(keep(c.getKeyExchangeFactories(), Algorithms::kex));
        c.setSignatureFactories(keep(c.getSignatureFactories(), Algorithms::signature));
        c.setCipherFactories(keep(c.getCipherFactories(), Algorithms::cipher));
        c.setMacFactories(keep(c.getMacFactories(), Algorithms::mac));
    }

    static boolean kex(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return !n.endsWith("-sha1") && !n.contains("group1-") && !n.contains("sha1@");
    }

    static boolean signature(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return !n.equals("ssh-rsa") && !n.startsWith("ssh-rsa-cert") && !n.contains("dss");
    }

    static boolean cipher(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return !n.endsWith("-cbc") && !n.contains("arcfour") && !n.contains("3des") && !n.contains("blowfish")
                && !n.equals("none");
    }

    static boolean mac(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return !n.contains("sha1") && !n.contains("md5") && !n.equals("none");
    }

    private static <T extends NamedResource> List<T> keep(List<T> all, Predicate<String> allowed) {
        return all.stream().filter(f -> allowed.test(f.getName())).toList();
    }
}
