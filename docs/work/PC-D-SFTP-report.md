# PC-D-SFTP report: folders on an SFTP server

PR #119 (`p1/D-sftp`), into `next`. Built by D, looked at by E. Design as built: `docs/design/sftp.md`; install guide:
`docs/install/integration.md` section 6, "Folders on an SFTP server", and the codes in section 14.

## What was built

- **Setting.** A folder export's target, and a watched folder's root, may be a folder on an SFTP server: the `sftp`
  setting of `IntegrationConfig`, with the type `config.SftpServer`. It holds:
  - host and port;
  - the user;
  - the sign-in: a password, or a private key with an optional passphrase, both as secret references;
  - the pinned host-key fingerprints (SHA-256, one or more);
  - the connect, sign-in and operation timeouts.

  It is checked when saved (`INT_CONFIG_SFTP_INVALID`) and stored in the integration's JSON as references only.
- **Port.** `folder.FileLocations` is the port in platform-integration. `FolderExport` and `WatchedFolder` ask it for
  the files of one pass, and `Unavailable` carries the outcome and code a pass stops with. Without the SFTP module, an
  SFTP folder is `INT_SFTP_NOT_INSTALLED`.
- **New module `platform-integration-sftp`**, on MINA SSHD 2.21.0. `SftpFileLocations` is its only public type.
  - **Connections.** The host goes through the address guard, and the connection goes only to the addresses it
    checked. The address is checked before any secret is read.
  - **Host keys.** The key is compared with the pinned fingerprints before anything is sent
    (`INT_SFTP_HOST_KEY_MISMATCH`), and is never trusted on first use. The screen can show the key the server presents
    without signing in.
  - **Algorithms.** Only current ones are offered (no SHA-1, DSA or CBC; strict KEX against Terrapin). A server with
    only old ones gets `INT_SFTP_NO_SHARED_ALGORITHM`.
  - **Sign-in.** Password or key, with the secret read per connection. An unreadable key gets
    `INT_SFTP_KEY_INVALID`. No user SSH files, agent or default identities are used.
  - **Bouncy Castle 1.87** is kept private: it is not added to the JVM's provider list, and a test fails if that list
    changes.
  - **Files** keep the folder rules of local folders:
    - files are created new, never over an existing one;
    - each file is flushed with `fsync@openssh.com` when the server offers it;
    - renames never replace;
    - links are never followed, read through or deleted through;
    - a delete walks the tree first.
  - **Timeouts.** Each operation has the operation timeout. One that runs past it closes the session, and the pass
    reports `INT_TIMEOUT`. A dropped connection is `INT_CONNECTION_LOST`.
  - **Messages.** None ever holds the server's text, a path or a secret.
- **`platform-integration-sftp-testkit`**: `MockSftpServer`, a real SFTP server on 127.0.0.1 over a temporary folder.
  It has password and key sign-in, host-key change, old-algorithms-only, refuse sign-in, no sftp subsystem, full disk,
  drop the connection, slow, corrupt the read-back, and down / up.
- **Spring wiring.** platform-integration-spring uses the module when it is on the class path.
- **Shared files.** Six new codes, in the catalogue and `code-names.txt`. Also the BOM, the module list, the CLAUDE.md
  rows and the API record. The app check gained the sftp testkit as a test dependency, so that `StableApiTest` can load
  its types.

## Tests

- `SftpFolderTest`: 23 tests against `MockSftpServer`. They cover the export and the watched folder end to end, every
  connection and sign-in code, the address rule before any connection (and since the look, before any secret read),
  full disk, dropped connection, read-back, timeout, an existing package folder, links (also a link in place of the
  configured folder), health and Test leaving nothing behind, and the JVM's providers unchanged.
- `AlgorithmsTest`, `SftpConfigTest` (the save checks and the stored form), and `IntegrationWiringTest` (the Spring
  wiring).
- CI runs the link tests; on a machine that cannot make links they skip.

## Look

E passed it at 17:06 with no musts and three shoulds, all taken in `32bd1b2`:

1. `isDirectory` used `stat`, which follows links. It now uses `lstat`, so a link is never a folder, the configured
   folder included. Test: a link in place of the export folder is `INT_FOLDER_NOT_FOUND`.
2. SFTP has no no-follow open, create or rename, so a link swapped in after the check is followed by the server. This
   cannot be closed on the client. The design note and the install guide now say so, and ask for an account whose
   folder tree no one else can change, ideally chrooted.
3. The operation timeout raced with a call that had just finished. Each operation and its alarm now race for one
   state. The alarm closes the session only when the call is still running, and a call the alarm won is a timeout.

E's note was also taken: the address check now runs before the secret is read. Test: a refused address makes no read
of the secret store.

## Follow-ups

- SFTP through `platform.outbound.*`, over `ProxyTunnel` (#122): MINA connects by itself, so it needs a
  one-connection relay on 127.0.0.1 or MINA's own proxy hook. Until then, the guide says to open the firewall from the
  app's server to the SFTP server.
- `AddressGuard.forInstallation` (named internal hosts) for SFTP hosts, once the module reads the installation's named
  hosts.
- Local folders follow a link at the configured folder (`LocalFiles.isDirectory`), while SFTP no longer does. E's
  judgement: leave it, since a link there is often a mount on purpose and nothing below it is followed. Install guide
  section 6 now says the difference in one paragraph.
