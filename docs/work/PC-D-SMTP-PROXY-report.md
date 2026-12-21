# PC-D-SMTP-PROXY report: the mail connection through the outbound settings

PR #123 (`p1/D-smtp-proxy`), into `next`, after #122 (`ProxyTunnel`). Built by D, looked at by E. Design note with the
design chat's answers and the build as it is: `docs/design/smtp-proxy.md`. Install guide: `docs/install/notifications.md`,
"Through the outbound settings".

## What was built

- **Setting.** `platform.notifications.mail.via-outbound` and `mail-servers.<name>.via-outbound` are off by default.
  Since 1.3.0 they already covered the Microsoft token request. Now they also cover the mail server's connection, for
  password sign-in, relay and Microsoft 365. With the setting on:
  - the mail server's name goes through the address rules;
  - the connection goes to the checked addresses, or through the installation's proxy (`CONNECT` with its Basic
    sign-in, and its bypass list).

  With the setting off, the sender connects as before.
- **Port.** `transport.SocketTransport` is the new port in platform-notifications: `open(host, port, connectTimeout)`
  and `tls()`. Its implementation in platform-notifications-spring sits over `ProxyTunnel`, and trusts the system's
  certificates plus the private CA. `EmailChannel` has a new constructor that takes a transport per mail server.
- **TLS.**
  - STARTTLS (587) checks the certificate on the configured name. Through the proxy, the sender wraps the socket so
    that the mail library sees the configured name and port rather than the proxy's.
  - Implicit TLS (465) is wrapped before the first SMTP byte: TLS 1.3 / 1.2, the HTTPS name check, and SNI for host
    names only.
- **Timeouts.** The read timeout is set before the handshake. The same wrapper carries the write timeout, which the
  mail library applies only to sockets it opens itself. A write still running at the deadline closes the socket and
  is `MAIL_TIMEOUT`. A write that finished first never is.
- **Login.** The password goes only through the session's authenticator, never into the mail properties.
- **Port 25** needs `mail.allow-port-25` (also per server). It is refused at start-up without `via-outbound` and on the
  hosted service, and also refused per connection.
- **Codes.** The `MAIL_*` codes are kept.
  - `MAIL_OUTBOUND_REFUSED` (kind REFUSED) covers a blocked address, port 25 not allowed and a refused proxy sign-in.
    Its message no longer says "It is tried again", and its cause and fix now cover the mail connection.
  - A proxy that refuses the tunnel is `MAIL_SERVER_UNREACHABLE`, retried, the same as the 1.3.0 HTTP calls.
  - A connection that runs out of time is `MAIL_TIMEOUT`.
  - A TLS failure on the tunnel is `MAIL_TLS_FAILED`.
  - Only the tunnel's `OUT_*` code is logged, never an address, header, reply or secret.
- **Docs.** The install guide, the design note's section 7 (as built), the release notes, the CLAUDE.md row, the API
  record and the catalogue.

## Tests

- `EmailViaTransportTest` (platform-notifications), 11 tests, GreenMail and a scripted SMTP server. They cover:
  - the mail sent on the transport's socket with the login, and a relay without a login;
  - a wrong password, which is still the login refusal;
  - the transport's failure kinds mapped to the mail codes;
  - a server that never answers (timeout);
  - STARTTLS required but not offered, and 465 with an untrusted certificate (`MAIL_TLS_FAILED`);
  - no transport, which connects directly as before;
  - the wrapper reporting the configured name and port with no lookup;
  - a write the server never takes, which times out and closes the socket;
  - quick writes, whose socket is never closed after their deadline.
- `SmtpViaOutboundTest` (platform-notifications-spring), 9 tests, with `MockProxy` and a TLS SMTP test server. They
  cover:
  - STARTTLS through the proxy, delivered with the login and the name checked;
  - 465 through the proxy;
  - the proxy's sign-in sent, and a wrong one being `MAIL_OUTBOUND_REFUSED`;
  - direct without a proxy, with the certificate checked on the configured name;
  - off by default, which connects directly;
  - internal or metadata addresses, which stop the app at start-up;
  - port 25, which needs its setting and is never allowed on the hosted service;
  - `via-outbound` without the outbound settings, which stops the app;
  - no secret in any start-up problem.

  The four TLS tests skip on the owner's laptop, where local TLS is re-signed, and ran and passed on CI with none
  skipped.

## Look

E passed it at 17:44 with no musts and one should: the write timeout could close the socket after a write that had
just finished. That is fixed in `a8b9099`: the write and its guard race for one state. E passed the re-look, and its
note is taken in `8f7cf4d`: a write the guard won is a timeout, even when it returned. E passed that too. The design
chat answered at 18:53: merge into `next`, off by default as built.

## Follow-ups

- `XOAUTH2` (Microsoft 365) over the tunnel has no test of its own. The token request goes through the outbound
  settings since 1.3.0, and the SMTP part runs on the same socket as password sign-in. A test with the mock token
  endpoint and the proxy would close it.
- The other mail codes that are not retried (`MAIL_LOGIN_REFUSED`, `MAIL_TLS_FAILED`, ...) still inherit "It is tried
  again" from the default message: offered as a separate change.
- MailSecurity NONE with a login sends AUTH in the clear, through the tunnel too (E's note; this predates this PR). A
  start-up note for NONE with a username would help IT.
- Monitoring's mail `ChannelCheck` (E's module) still connects directly when `via-outbound` is on; worth a check.
