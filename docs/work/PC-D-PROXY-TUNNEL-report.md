# PC-D-PROXY-TUNNEL report: `ProxyTunnel` in platform-outbound

PR #122 (`p1/D-proxy-tunnel`), into `next`. Built by D, looked at by C.

## What was built

`com.documentplatform.outbound.ProxyTunnel` gives a plain connected socket for protocols other than HTTP: SMTP now,
SFTP next.

- `open(installation, secrets, host, port, connectTimeout)` uses the installation's own `AddressGuard`. The overload
  `open(installation, guard, secrets, host, port, connectTimeout)` takes a guard the caller built, for example
  `AddressGuard.forInstallation(installation, internalHosts)`.
- **Order of steps.**
  1. Check the host's form.
  2. Run the address check (metadata always refused, internal addresses per the installation, every resolved address).
  3. Read the proxy password through the `SecretResolver`, only when a proxy with sign-in is used.
  4. Connect.

  A refused address therefore never touches the secret store.
- **Without a proxy, or for a host on the proxy's bypass list:** the socket goes straight to the addresses the check
  returned, tried in order. There is no second lookup, so DNS rebinding is not followed.
- **Through the proxy:** the socket sends `CONNECT host:port` by name, with `Proxy-Authorization: Basic` when the proxy
  has a user. The proxy's answer is read byte by byte, at most 8 KiB, so the server's first bytes (an SMTP greeting, an
  SSH banner) stay in the socket for the caller.
- **Timeouts:** one deadline covers the whole opening: the connect plus the proxy's answer.
- **Failures:** `Outbound.Failure` with an existing `OUT_*` code, never an address, header, answer or secret.
  - 407 is `OUT_PROXY_SIGN_IN_REFUSED`.
  - Any other answer that is not 2xx is `OUT_PROXY_REFUSED`.
  - A host that is not a host name or an IP literal is `OUT_HOST_UNKNOWN`.
  - An unreadable password is `OUT_SECRET_UNAVAILABLE` or `OUT_SECRET_NOT_FOUND`.
  - A bad port or timeout, or a proxy with sign-in but no resolver, is an `IllegalArgumentException` (the caller's
    mistake).
  - The socket is closed on every failure path.
- **Port rules:** left to the caller. The mail sender refuses port 25 unless it is allowed; that is its own setting.

No new code was added: every failure is an existing `OUT_*` code. The API record gained the class's three lines.

## Tests

`ProxyTunnelTest` sits in platform-integration-testkit, next to `MockProxy`, and has 14 tests. They cover:
- without a proxy: the checked address, with the name looked up once;
- through the proxy: the host asked for by name, bytes both ways;
- Basic sign-in on the CONNECT, and a wrong password (407);
- a missing or unreadable password, which stops before anything is sent;
- a proxy that refuses the tunnel;
- an answer over 8 KiB or one that is not HTTP;
- a bypassed host, which goes directly;
- blocked addresses refused before any connection, with or without the proxy;
- nothing listening (can't connect);
- a proxy that never answers (timeout);
- the server's first bytes after the proxy's answer, kept in the socket;
- a host that could break the CONNECT line, and bad arguments;
- an IPv6 literal, bracketed on the CONNECT line.

CI ran all 14, none skipped.

## Look

C passed it at 17:15 with no musts, no shoulds and three notes:
- `HOST` accepts an unbalanced bracket. This is harmless: it ends as `OUT_HOST_UNKNOWN`.
- Through a proxy, the proxy resolves the name again. This is the same as `Outbound`, and documented.
- The guard overload trusts the guard it is given. `forInstallation` already keeps internal hosts off the hosted
  service, and refuses loopback since #116.

None needed a change. Before the merge, `next` was merged in. The conflicts were in the CLAUDE.md platform-outbound row
and the 1.4.0 release notes, and both sides were kept. The build checks passed again.

## Follow-ups

- SFTP through the tunnel: MINA SSHD connects by itself, so it needs a one-connection relay on 127.0.0.1, or MINA's own
  proxy hook. Next item.
- The HOST pattern could say `\[[0-9A-Fa-f:.]+]|[0-9A-Fa-f:.]+` when the line is next touched (C's note 1).
