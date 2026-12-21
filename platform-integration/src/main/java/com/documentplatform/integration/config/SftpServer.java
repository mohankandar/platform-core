package com.documentplatform.integration.config;

import com.documentplatform.notifications.secret.SecretRef;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The SFTP server a folder export's folder or a watched folder's root is on. Without one the folder is local (a disk
 * or a network share). Everything the folder kinds promise holds on the server too; the server's host key is always
 * checked against the pinned fingerprints, never accepted on first sight. Checked when saved ({@link ConfigCheck},
 * {@code INT_CONFIG_SFTP_INVALID} naming the setting); secrets only by reference.
 *
 * @param host             the server's name or address, checked by the address rules like every outbound address
 * @param port             1-65535
 * @param user             the account on the server
 * @param signIn           password or private key, by secret reference
 * @param hostKeys         the pinned host key fingerprints, {@code SHA256:<base64>} as {@code ssh-keygen -lf} prints
 *                         them; 1 to {@value #MAX_HOST_KEYS} (two while the server's key is being changed)
 * @param connectTimeout   for the TCP connection and the SSH handshake
 * @param signInTimeout    for the sign-in
 * @param operationTimeout for each read, write, list or rename
 */
public record SftpServer(String host, int port, String user, Login signIn, List<String> hostKeys,
                         Duration connectTimeout, Duration signInTimeout, Duration operationTimeout) {

    public static final int DEFAULT_PORT = 22;
    public static final int MAX_HOST_KEYS = 4;
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration DEFAULT_SIGN_IN_TIMEOUT = Duration.ofSeconds(15);
    public static final Duration DEFAULT_OPERATION_TIMEOUT = Duration.ofSeconds(60);
    /** The longest any of the three timeouts may be. */
    public static final Duration MAX_TIMEOUT = Duration.ofMinutes(10);

    private static final Pattern HOST_NAME = Pattern.compile(
            "(?=.{1,253}$)[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]{2,45}");
    private static final Pattern FINGERPRINT = Pattern.compile("SHA256:[A-Za-z0-9+/]{43}");

    /** How the platform signs in: a password or a private key, each read from the secret store for every connection. */
    public sealed interface Login permits Password, Key {
    }

    /** @param password the account's password */
    public record Password(SecretRef password) implements Login {
        public Password {
            Objects.requireNonNull(password, "password");
        }
    }

    /**
     * @param privateKey the private key, OpenSSH or PKCS#8 PEM text
     * @param passphrase the key's passphrase, or null for a key without one
     */
    public record Key(SecretRef privateKey, SecretRef passphrase) implements Login {
        public Key {
            Objects.requireNonNull(privateKey, "privateKey");
        }
    }

    public SftpServer {
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(signIn, "signIn");
        hostKeys = hostKeys == null ? List.of() : List.copyOf(hostKeys);
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        signInTimeout = signInTimeout == null ? DEFAULT_SIGN_IN_TIMEOUT : signInTimeout;
        operationTimeout = operationTimeout == null ? DEFAULT_OPERATION_TIMEOUT : operationTimeout;
    }

    /** Port 22 and the default timeouts. */
    public static SftpServer of(String host, String user, Login signIn, List<String> hostKeys) {
        return new SftpServer(host, DEFAULT_PORT, user, signIn, hostKeys, null, null, null);
    }

    public SftpServer withPort(int p) {
        return new SftpServer(host, p, user, signIn, hostKeys, connectTimeout, signInTimeout, operationTimeout);
    }

    public SftpServer withHostKeys(List<String> keys) {
        return new SftpServer(host, port, user, signIn, keys, connectTimeout, signInTimeout, operationTimeout);
    }

    public SftpServer withTimeouts(Duration connect, Duration signIn, Duration operation) {
        return new SftpServer(host, port, user, this.signIn, hostKeys, connect, signIn, operation);
    }

    /** A host name or an IP address (v4, or v6 without brackets). */
    public static boolean validHost(String h) {
        return h != null && (HOST_NAME.matcher(h).matches() || h.contains(":") && IPV6.matcher(h).matches());
    }

    /** {@code SHA256:} and 43 base64 characters without padding, as {@code ssh-keygen -lf} prints it. */
    public static boolean validFingerprint(String f) {
        return f != null && FINGERPRINT.matcher(f).matches();
    }

    /** 1-64 characters, no control characters, no space. */
    public static boolean validUser(String u) {
        return u != null && !u.isEmpty() && u.length() <= 64 && u.chars().noneMatch(c -> c <= 0x20 || c == 0x7f);
    }

    /**
     * A folder on the server: absolute ({@code /…}, not {@code //…}), at most 1000 characters, no control characters,
     * no backslash, no {@code .} or {@code ..} part.
     */
    public static boolean validPath(String p) {
        if (p == null || p.isEmpty() || p.length() > 1000 || !p.startsWith("/") || p.startsWith("//")) return false;
        if (p.chars().anyMatch(c -> c < 0x20 || c == 0x7f || c == '\\')) return false;
        for (String part : p.split("/")) {
            if (part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }
}
