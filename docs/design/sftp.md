# SFTP for integrations (platform-integration-sftp)

Status: built (approved by the design chat 20 Dec 2026). Install guide: `docs/install/integration.md`, section 6,
"Folders on an SFTP server".

An installation can take files in from an SFTP server and deliver files to one, with the same rules as the folder
kinds that exist today. Folder export (`FOLDER_EXPORT`) and the watched folder (`WATCHED_FOLDER`) stay what they are;
SFTP is a second **place** they can work on, next to a local disk or a network share. Everything they promise
(partial names, rename into place, manifest last, read-back check, claim by rename, `_archive` / `_problem` /
`_quarantine`, virus scan, never following links) holds over SFTP too.

## 1. What an admin configures

An integration of those two kinds gets an optional SFTP server, `IntegrationConfig.sftp()` (record
`config.SftpServer`, set with `withSftp`). Without one the folder is local, as before. With one, the folder export's
`folder` and the watched folder's `root` are paths on that server.

| Setting | Meaning |
|---|---|
| `host` | Server name or address. Checked by the address rules like every outbound address. |
| `port` | 1–65535, default 22. |
| `user` | The account name on the server. |
| `signIn` | `SftpServer.Password` (secret reference to the password) or `SftpServer.Key` (secret reference to an OpenSSH or PKCS#8 private key, optional second reference to its passphrase). Secrets only by reference, under the integration's own entity (`SecretScope`), read through the app's `SecretResolver` for every connection, so a rotated secret is picked up without a restart. |
| `hostKeys` | One to four pinned host key fingerprints, `SHA256:<base64>` as `ssh-keygen -lf` prints them. Required. Two while the server's key is being changed. |
| folder / root | An absolute server path (`/inbound/acme`): not `//…`, no backslash, no `.` or `..` parts. |
| timeouts | `connectTimeout` (default 10 s), `signInTimeout` (15 s), `operationTimeout` (each read, write, list, rename: 60 s); each 1 s to 10 minutes. The existing `Limits` (file size, package size, documents) apply as before. |

Stored in the integration configuration (`platform-integration-config/1`, new optional member `sftp`, no new format
version) with secret references only. `ConfigCheck` checks it when saved (`INT_CONFIG_SFTP_INVALID` naming the
setting; a literal address the address rules refuse is `INT_CONFIG_ADDRESS_INVALID`; a name is checked at each
connection). On the hosted service a local folder or share is refused as before; an SFTP folder is allowed there.

## 2. How it plugs in

- platform-integration has the port `folder.FileLocations`: for one pass, `forExport` / `forWatch` open the files of
  the integration's folder and the pass closes them at its end. `FileLocations.local()` and `FileLocations.only(files)`
  give local folders (or a test's mock folder) and refuse an SFTP folder with `INT_SFTP_NOT_INSTALLED`.
  `FolderExport` and `WatchedFolder` take a `FileLocations`; their earlier constructors stay and mean "local only".
  A folder export opens the place only after everything that can be refused without it (limits, names) was checked.
- platform-integration does **not** depend on the SSH library. The module `platform-integration-sftp` (package
  `com.documentplatform.sftp`) gives `SftpFileLocations`: one SSH connection and one SFTP channel per pass for an
  integration with an SFTP server, the local files for the others. Its `presentedHostKey` reads the key the server
  presents, without signing in, for the admin screen.
- Over SFTP the folder operations keep the local rules:

| Folder operation | Over SFTP |
|---|---|
| create + close | Opened with create-new (refused if the file exists). On close, `fsync@openssh.com` when the server offers it. |
| rename, move | Plain SFTP rename, which never replaces; the replacing `posix-rename@openssh.com` is never used. A target that exists is refused first. |
| link | `lstat`: a symbolic link, or anything not a plain file or folder, counts as a link and is never followed, deleted through or walked; it is never a folder either, the configured folder included. A delete walks the whole tree first and refuses at a link before deleting anything. |
| what cannot be closed | SFTP has no no-follow open, create or rename: the server acts on the path as it is when the request arrives. A link swapped in after the client's `lstat` is followed by the server. Only the server can close that: the install guide asks for an account whose folder tree no one else can change, ideally chrooted to it. |
| real path | The server's `realpath`, to check that a file stays inside the configured folder. |
| free space | `statvfs@openssh.com` when offered; otherwise unknown, the space check before writing is skipped and a full disk shows on the write (`INT_FOLDER_FULL`). |
| reachable | The session is open. |
| list | Entries with type, size and modified time from the server, without following links. |

- **Read-back check:** each document is read back from the server and its SHA-256 and size compared with what was
  sent, as for a local folder (`INT_INTEGRITY_MISMATCH`). Always; no size-only setting (design chat).
- **Codes:** folder-level outcomes keep the `INT_FOLDER_*` and `INT_WATCH_*` codes; connections reuse the codes that
  already say the same thing (`INT_CANT_CONNECT`, `INT_CONNECT_TIMEOUT`, `INT_TIMEOUT`, `INT_CONNECTION_LOST`,
  `INT_SIGN_IN_REFUSED`, `INT_ADDRESS_BLOCKED`, `INT_HOST_UNKNOWN`, `INT_SECRET_NOT_FOUND`, `INT_SECRET_UNAVAILABLE`).
  A dropped connection or a timeout during a pass is reported as such, not as a folder problem
  (`ExportFiles.placeFailure`).

## 3. Connection and safety

- **Address:** the host goes through `AddressGuard.checked(host, false)` (cloud metadata always refused, internal
  addresses only when the installation allows them, every resolved address checked). The SSH client then connects
  only to the **addresses the guard returned**, never resolving the name again (pinning, as `Outbound` does for HTTP).
- **Host key:** always checked against the pinned fingerprints during the key exchange, before sign-in. There is no
  "accept any" and no "trust on first use". A key not in the list stops the connection
  (`INT_SFTP_HOST_KEY_MISMATCH`); the admin screen can show the presented key (`presentedHostKey`) to compare with the
  owner's; the platform never adds it by itself.
- **Algorithms:** MINA SSHD's defaults without SHA-1 (key exchange, the `ssh-rsa` signature, MACs), DSA, CBC, RC4,
  3DES, Blowfish, MD5 or "none". A server with nothing else is refused (`INT_SFTP_NO_SHARED_ALGORITHM`).
- **Sign-in:** password or public key only, the one the integration names; keyboard-interactive off; nothing from the
  user's SSH files (`~/.ssh/config`, keys, known hosts) is read; no shell, no forwarding, only the `sftp` subsystem.
- **Timeouts:** connect, sign-in and every operation have their own. MINA SSHD has no per-request timeout for SFTP, so
  each operation runs under a watchdog: one that takes longer closes the session and the pass reports `INT_TIMEOUT`,
  leaving only its own `.partial` names. The time the app's handler spends between operations does not count.
- **Messages:** our own texts only; never the server's error text (it can echo paths and names), a path, a password,
  a key or file content. The server's status code is mapped to the JDK's exception types the folder rules know.
- **Proxy:** SFTP connects directly in this release. `ProxyTunnel` (HTTP `CONNECT`) comes in platform-outbound from
  session C after its address guard work; SFTP and the SMTP sender then go through it (design chat).

## 4. Codes (`IntegrationCode`)

| Code | Kind | When |
|---|---|---|
| `INT_SFTP_HOST_KEY_MISMATCH` | NEEDS_PERSON | The server's key is not one of the pinned fingerprints; stopped before sign-in. |
| `INT_SFTP_NO_SHARED_ALGORITHM` | REFUSED | The server offers only algorithms we do not allow. |
| `INT_SFTP_KEY_INVALID` | REFUSED | The private key from the secret store cannot be read (format, wrong passphrase). |
| `INT_SFTP_NO_SFTP` | REFUSED | Signed in, but the server does not offer the `sftp` subsystem to this account. |
| `INT_SFTP_NOT_INSTALLED` | REFUSED | The folder is on an SFTP server, but the app has no `platform-integration-sftp`. |
| `INT_CONFIG_SFTP_INVALID` | REFUSED | An SFTP setting cannot be saved, or an SFTP server on another kind. |

The proposal had `INT_SFTP_CANT_CONNECT` and `INT_SFTP_CONNECTION_LOST` too; the existing `INT_CANT_CONNECT` and
`INT_CONNECTION_LOST` say the same, so they are used (one meaning, one code).

## 5. Test action and health

- **Test** (admin's button): connect, check the host key, sign in, write the fake package into
  `platform-test-<timestamp>` and remove it, as for a local folder.
- **Health** per integration: the same probe as for a local folder (one probe file written and removed); the host key
  and sign-in are checked each time.

## 6. Testkit (`platform-integration-sftp-testkit`, test scope only)

`MockSftpServer`: an SFTP server from the same library on 127.0.0.1, on a free port, over a temporary folder, with a
host key made at run time (`hostKeyFingerprint()`). Users with a password, or a key made at run time and given back as
OpenSSH key text (optionally with a passphrase). Switches: `down` / `up`, `slow`, `refuseSignIn`, `changeHostKey`,
`oldAlgorithmsOnly`, `withoutSftp`, `fullAfter`, `dropAfter`, `corruptReads`; `signIns()` counts sign-ins. Every test
runs against it; no external server, no container.

## 7. Library

| Library | Version | Licence | Why |
|---|---|---|---|
| Apache MINA SSHD: `sshd-core`, `sshd-common`, `sshd-sftp` | 2.21.0 (newest release; 3.0.0 is still a milestone) | Apache-2.0 | Maintained Java SSH client and server; the same library is the test server. |
| Bouncy Castle `bcprov-jdk18on` | 1.87 (newest release) | Bouncy Castle Licence (MIT) | MINA SSHD 2.21.0 has no Ed25519 without it on Java 21 ("EdDSA provider not supported"). The other choice, `net.i2p.crypto:eddsa` 0.3.0, has had no release since 2018. |
| `slf4j-api` (needed by MINA SSHD) | the tree's `slf4j.version` | MIT | Already used in the tree. |

**Bouncy Castle stays private to the SSH code.** By default MINA SSHD adds Bouncy Castle to the JVM's security
providers the first time it loads, which would change what every other part of the app (TLS, platform-crypto, the
app's own code) gets from the JDK. The module sets `org.apache.sshd.security.provider.BC.useNamed=false` before MINA
SSHD loads (every class of the module that touches it does so first; an app's own value of the property is kept), so
Bouncy Castle is used as a private instance. A test fails if the JVM's provider list changes.

## 8. Wiring and module list

- `platform-integration-sftp` and its testkit are in the root module list and `platform-bom`.
- Spring: `platform-integration-spring` makes a `FileLocations` bean (`SftpFileLocations`, on the app's
  `SecretResolver`) when `platform-integration-sftp` is on the classpath (optional dependency), and gives it to
  `FolderExport` and `WatchedFolder`; integrations without an SFTP server keep the app's `ExportFiles` /
  `WatchFiles` or the local files. No new settings.
