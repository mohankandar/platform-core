# SFTP for integrations (platform-integration-sftp)

Status: PROPOSAL. Nothing in it is built yet.

An installation can take files in from an SFTP server and deliver files to one, with the same rules as the folder
kinds that exist today. Folder export (`FOLDER_EXPORT`) and the watched folder (`WATCHED_FOLDER`) stay what they are;
SFTP is a second **place** they can work on, next to a local disk or a network share. Everything they promise
(partial names, rename into place, manifest last, read-back check, claim by rename, `_archive` / `_problem` /
`_quarantine`, virus scan, never following links) holds over SFTP too.

## 1. What an admin configures

A folder export or a watched folder gets an optional `sftp` part. Without it the folder is local, as today.

| Setting | Meaning |
|---|---|
| `host` | Server name or address. Checked by `AddressGuard` like every outbound address. |
| `port` | 1–65535, default 22. |
| `user` | The account name on the server. |
| `signIn` | `PASSWORD` (secret reference to the password) or `KEY` (secret reference to an OpenSSH or PKCS#8 private key, optional second reference to its passphrase). Secrets only by reference, read through the app's `SecretResolver` for every connection, so a rotated secret is picked up without a restart. |
| `hostKeys` | One or more pinned host key fingerprints, `SHA256:<base64>` as `ssh-keygen -lf` prints them. Required. Two may be listed while the server's key is being changed. |
| `folder` | The folder on the server, an absolute path (`/inbound/acme`). No `.` or `..` parts, same character rules as today. |
| `timeouts` | Optional: `connect` (default 10 s), `signIn` (15 s), `operation` (each read, write, list, rename: 60 s). The existing `Limits` (file size, package size, documents) apply as today. |

Stored in the integration configuration (`platform-integration-config/1`, new optional member, no new format
version) with secret references only. `ConfigCheck` checks it when saved (`INT_CONFIG_*`): host, port, user, at
least one well-formed fingerprint, folder, sign-in type with its references. On the hosted service a local folder is
refused as today; an SFTP folder is allowed there.

## 2. How it plugs in

- platform-integration gets one new small port, `folder.FileLocations`: given the stored integration, it opens the
  files for one pass (`ExportFiles` for an export, `WatchFiles` for a watched folder) and closes them after
  (`AutoCloseable`). The built-in one gives `LocalFiles` as today. `FolderExport` and `WatchedFolder` take a
  `FileLocations` instead of one fixed `ExportFiles` / `WatchFiles`; their existing constructors stay and mean
  "local only".
- platform-integration does **not** depend on the SFTP library. The new module `platform-integration-sftp`
  (package `com.documentplatform.sftp`) gives `SftpFileLocations`, which uses the local files for local folders
  and an `SftpFiles` (implements `WatchFiles`) for folders with an `sftp` part. One SSH connection and one SFTP
  channel per pass, closed at the end of the pass.
- `SftpFiles` uses Apache MINA SSHD's SFTP file system (`java.nio.file.Path` over SFTP), so the export and watch
  code work on the same `Path` calls they use today. Where SFTP differs, `SftpFiles` does the right thing itself:

| Port call | Over SFTP |
|---|---|
| `create` + `close` | Opens with create-new (fails if the file exists). On close, `fsync@openssh.com` when the server offers it. |
| `rename`, `move` | Plain SFTP rename, which never replaces. `posix-rename@openssh.com` (which replaces) is never used. A target that exists is checked before and refused after. |
| `link` | `lstat`: a symbolic link (or anything not a plain file or folder) counts as a link and is never followed, deleted through or walked. |
| `realPath` | The server's `realpath`, to check that a file stays inside the configured folder. |
| `usableSpace` | `statvfs@openssh.com` when offered. When not, the space is unknown and the space check before writing is skipped (a full disk then shows as `INT_FOLDER_FULL` on the write). The port gets a way to say "unknown". |
| `reachable` | The connection, host key check and sign-in succeeded. |
| `list` | Entries with type, size and modified time from the server (seconds), read without following links. The watched folder's stable and incomplete times work on those. |

- **Read-back check:** after each document is written, it is read back from the server and its SHA-256 and size
  compared with what was sent, as for a local folder (`INT_INTEGRITY_MISMATCH`). This doubles the traffic per file;
  see question 3.
- **Folder-level outcomes keep their codes:** not found, no permission, full, exists different, write failed and
  link refused are the same `INT_FOLDER_*` codes for a local folder and an SFTP folder. Only what is new about SFTP
  (connection, host key, sign-in) gets an `INT_SFTP_*` code.

## 3. Connection and safety

- **Address:** the host goes through `AddressGuard.checked(host, …)` (cloud metadata always refused, internal
  addresses only when the installation allows them, every resolved address checked). The SSH client then connects
  to the **address the guard returned**, never resolves the name again (pinning, as `Outbound` does for HTTP). The
  host name is kept for the host key check and the messages.
- **Host key:** always checked against the pinned fingerprints. There is no "accept any" and no "trust on first
  use" setting. A key not in the list stops the connection before sign-in (`INT_SFTP_HOST_KEY_MISMATCH`). The
  message tells the admin the fingerprint the server presented (public information), so they can compare it with
  the one the server's owner gives them; the platform never adds it by itself.
- **Algorithms:** host keys `ssh-ed25519`, ECDSA (P-256/384/521), `rsa-sha2-256` / `rsa-sha2-512`. Not `ssh-rsa`
  with SHA-1, no DSA, no CBC ciphers, no SHA-1 MACs, no SHA-1 key exchange. No shared algorithm is
  `INT_SFTP_NO_SHARED_ALGORITHM`.
- **Sign-in:** password or public key only; keyboard-interactive and agent forwarding are off; no port forwarding,
  no shell, only the `sftp` subsystem.
- **Timeouts:** connect, sign-in and every operation have their own; a pass that hits one stops with `INT_TIMEOUT`
  and leaves only its own `.partial` files, as today.
- **Logs and messages:** the host, port, user and fingerprints may appear (they are configuration, not secrets).
  Never a password, key, passphrase, file content or the server's own error text (it can echo paths and names
  from the customer's side); the server's status code is mapped to our code and the text is dropped.
- **Proxy:** see question 1.

## 4. Codes (`IntegrationCode`, `INT_SFTP_*`)

| Code | Kind | When |
|---|---|---|
| `INT_SFTP_CANT_CONNECT` | FAILED | No TCP connection, or the server closed it before the SSH handshake. Retried at the next pass. |
| `INT_SFTP_HOST_KEY_MISMATCH` | REFUSED | The server's key is not one of the pinned fingerprints. |
| `INT_SFTP_NO_SHARED_ALGORITHM` | REFUSED | The server offers only algorithms we do not allow. |
| `INT_SFTP_SIGN_IN_REFUSED` | REFUSED | The server refused the password or key. |
| `INT_SFTP_KEY_INVALID` | REFUSED | The private key from the secret store cannot be read (format, wrong passphrase). |
| `INT_SFTP_NO_SFTP` | REFUSED | Signed in, but the server does not offer the `sftp` subsystem to this account. |
| `INT_SFTP_CONNECTION_LOST` | FAILED | The connection dropped during the pass. Retried; only `.partial` names were written. |

Address refusals keep the existing outbound codes mapped to `INT_*` (`IntegrationCode.of`), and secrets the existing
`SECRET_NOT_FOUND` / `SECRET_UNAVAILABLE` meaning. Each new code gets its message, cause and fix in
`IntegrationCode.codes.properties`, and the catalogue is regenerated in the same change.

## 5. Test action and health

- **Test** (admin's button): connect, check the host key, sign in, check the folder, write and remove one
  `platform-test-<timestamp>` file, as for a local folder. When the host key does not match it says so and shows
  the presented fingerprint.
- **Health** per integration: the same probe without leaving a file; the host key and sign-in are checked each time.

## 6. Testkit (`platform-integration-sftp-testkit`, test scope only)

`MockSftpServer`: an SFTP server from the same library on 127.0.0.1, on a free port, over a temporary folder, with a
host key made at run time (its fingerprint given to the test). Users with a password or a key made at run time.
Switches: down, slow, refuse sign-in, a different host key, only old algorithms, no `sftp` subsystem, full after N
bytes, no `statvfs`, a rename that replaces (to prove we never rely on it), drop the connection after N bytes,
corrupt what is read back, a link in the folder. Every test runs against it; no external server, no container.

## 7. Library

| Library | Version | Licence | Why |
|---|---|---|---|
| Apache MINA SSHD: `sshd-core`, `sshd-common`, `sshd-sftp` | 2.21.0 (newest release, Maven Central; 3.0.0 is still a milestone) | Apache-2.0 | Maintained Java SSH client and server; SFTP file system on `java.nio.file`; the same library serves as the test server. |
| Bouncy Castle `bcprov-jdk18on` | 1.87 (newest release) | Bouncy Castle Licence (MIT) | MINA SSHD 2.21.0 has no Ed25519 without it on Java 21 (checked: "EdDSA provider not supported"). The other choice, `net.i2p.crypto:eddsa` 0.3.0, has had no release since 2018. |
| `slf4j-api` (needed by MINA SSHD) | the version Spring Boot 4.2 manages | MIT | Already used in the tree. |

Nothing else.

Checked with a throwaway project (not in the repo) on Java 21: an Ed25519 host key and user key, the pinned
`SHA256:` fingerprint accepted and a different one refused before sign-in, create-new refused on an existing file
(`SSH_FX_FILE_ALREADY_EXISTS`), rename onto an existing file refused (`FileAlreadyExistsException`), the server
offers `fsync@openssh.com`, and MINA's own server has no `statvfs` (the "space unknown" path is real).

**Bouncy Castle stays private to the SSH code.** By default MINA SSHD adds Bouncy Castle to the JVM's security
providers, which would change what every other part of the app (TLS, platform-crypto, the app's own code) gets
from `Security.getProvider`. The module sets MINA SSHD to use it as a private instance
(`org.apache.sshd.security.provider.BC.useNamed=false`; checked: Ed25519 works and the JVM's provider list is
unchanged), and a test in the build step fails if the JVM's provider list changes.

## 8. Wiring and module list

- `platform-integration-sftp` and its testkit added to the root module list and `platform-bom` (the testkit too,
  like the other testkits).
- Spring: see question 2.
- Install guide: a section in `docs/install/integration.md` (host key fingerprints: how to get them from the
  server's owner and check them; key or password in the secret store; firewall).

## Questions for the design chat

1. **Proxy.** SFTP cannot go through the HTTP proxy the way HTTPS does: it needs a raw tunnel (HTTP `CONNECT` to
   port 22). SMTP through the proxy (my item 3) needs the same tunnel. Options: (a) a small shared `ProxyTunnel` in
   platform-outbound (C's module) that opens a `CONNECT` tunnel with the proxy's sign-in and the address guard,
   used by SFTP and SMTP; (b) SFTP direct only in 1.5.0, with a clear `INT_SFTP_PROXY_NOT_SUPPORTED` when the
   installation sends everything through a proxy. **Recommendation: (a)**, built by me in platform-outbound with
   C's look (or by C if C prefers), first piece of the SFTP build, so the SMTP item reuses it.
2. **Spring wiring.** (a) In `platform-integration-spring`, used when `platform-integration-sftp` is on the
   classpath (optional dependency), the same `platform.integration.*` settings; (b) a separate
   `platform-integration-sftp-spring`. **Recommendation: (a)**, fewer modules and nothing new for the app to add
   but the jar.
3. **Read-back.** Reading every file back doubles the traffic. (a) Always, as for a local folder; (b) a per-integration
   switch to compare size only, for large files on slow links. **Recommendation: (a)** in 1.5.0, (b) only if an
   installation asks.
4. **Package name.** CLAUDE.md says a new module uses `com.documentplatform.<capability>`. **Recommendation:**
   `com.documentplatform.sftp`; the alternative is `com.documentplatform.integration.sftp`, closer to where it plugs in.
