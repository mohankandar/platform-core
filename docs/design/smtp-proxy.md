# SMTP through the outbound settings (platform-notifications, 1.5.0)

Status: approved by the design chat (20 Dec 2026, answers in section 6). Built once `ProxyTunnel` (platform-outbound) is merged.

Since 1.3.0, the Microsoft sign-in token request and the Teams and Slack posts go through platform-outbound when
`via-outbound` is set (`docs/design/notifications.md`, "Added in P059"). The SMTP connection itself still goes
directly from the JVM to the mail server: no address check, no proxy. This note covers that last part: the SMTP
connection of `email.EmailChannel` through `ProxyTunnel`.

## 1. What changes for IT

- `platform.notifications.mail.via-outbound` and `mail-servers.<name>.via-outbound` (existing settings, default
  false) now also cover the **SMTP connection**, for every sign-in: password, relay without a login, and Microsoft
  365. The 1.3.0 start-up warning "nothing of it goes through platform.outbound yet" goes away.
- With the setting on:
  - the mail server's name is checked by the address rules (cloud metadata always refused, internal addresses only
    when the installation allows them or names the host, section 4);
  - the connection goes to the addresses the check returned;
  - the connection goes through the installation's proxy (`platform.outbound.proxy.*`, with its bypass list and
    Basic sign-in), or directly when there is no proxy or the host is in the bypass list.
- With the setting off, nothing changes: the 1.4.0 code path runs as it is.

## 2. How it is built

`ProxyTunnel.open(installation, secretResolver, host, port, connectTimeout) → Socket` (C, agreed 16:54) gives a
plain socket to the mail server:
- through the proxy, after `CONNECT host:port`; or
- directly to the checked address.

Angus Mail takes that socket as it is: `SMTPTransport.connect(Socket)` speaks SMTP on a socket the caller has
already connected. It needs no socket factory and no Angus proxy properties. Angus's own `mail.smtp.proxy.*` and
`socks.*` are never set: they would bypass the address rules, and the proxy password would end up in a
`Properties` object.

| `MailSecurity` | Over the tunnel socket |
|---|---|
| `STARTTLS` (587) | Protocol `smtp` on the plain socket. Angus sends `STARTTLS` (`starttls.required=true`, as today) and wraps the same socket with `ssl.socketFactory` (the private CA factory, as today), `checkserveridentity=true`, TLS 1.3 / 1.2. The host name check uses the configured name, not the address. |
| `TLS` (465) | Wrapped by us before Angus sees it: `SSLSocketFactory.createSocket(socket, host, port, true)` from the same trust (system + private CA), endpoint identification `HTTPS`, SNI on the name, TLS 1.3 / 1.2, handshake done. Then protocol `smtp` on the TLS socket, so Angus does not wrap it a second time. |
| `NONE` (25) | Only with `mail.allow-port-25` (section 4). Plain SMTP on the socket. |

- **Sign-in:** `connect(Socket)` signs in with `mail.smtp.user` and the session's `Authenticator`. The password, or
  the Microsoft token for `XOAUTH2`, is given to it in memory for this one send and never put in `Properties`.
  `mail.debug` and `mail.debug.auth` stay off; the SMTP trace loggers are capped at INFO, as today.
- **Microsoft 365:** unchanged. The token request goes through `HttpTransport` (1.3.0). `smtp.office365.com:587`
  with STARTTLS and `XOAUTH2` now goes through the tunnel as well. Classification (`classifyMicrosoft`) and
  invalidating the token on `MAIL_OAUTH_SEND_AS_NOT_ALLOWED` / `MAIL_SMTP_AUTH_DISABLED` stay as they are.
- **Timeouts:**
  - connect: `MailServer.connectTimeout`, given to the tunnel (proxy connect + `CONNECT` answer);
  - each reply: `readTimeout` as `SO_TIMEOUT` on the socket;
  - writes: Angus's `writetimeout` only covers sockets it makes itself, so the tunnel socket gets the same guard
    (a write that takes longer than `readTimeout` closes the socket).
- **One connection per send,** as today. The reconnect inside a send (when the server drops between recipients)
  opens a new tunnel.

## 3. Codes

The existing mail family (`FailureCode`, `MAIL_*`) stays: one meaning, one code.

| When | Code |
|---|---|
| The tunnel refuses: address blocked, proxy refused `CONNECT`, proxy sign-in refused (407), port not allowed | `MAIL_OUTBOUND_REFUSED`, not retried (existing; its text widens from "Microsoft sign-in" to "the mail server or Microsoft sign-in") |
| Proxy or mail server unreachable, `CONNECT` not answered in time | `MAIL_SERVER_UNREACHABLE` / `MAIL_TIMEOUT` (existing, retried) |
| TLS fails on the tunnel (STARTTLS or 465) | `MAIL_TLS_FAILED` (existing) |
| Everything after the connection | Unchanged |

The tunnel's `OUT_*` code goes to the failure log as the cause. The mail code is what the destination's health and
the outbox show. Never an address, a header or a server's reply text.

## 4. Port 25 and named hosts

- Port 25: `platform.notifications.mail.allow-port-25`, default false, on premises only (refused at start-up on
  the hosted service). Without it, a mail server on port 25 with `via-outbound` is refused at start-up, and at send
  time with `MAIL_OUTBOUND_REFUSED`. The setting is passed to the tunnel, which refuses 25 unless told otherwise.
- An internal relay (Exchange on premises) is reached when the installation allows internal addresses, or names the
  relay with `AddressGuard.forInstallation` (#116). The mail settings get no list of their own.

## 5. Tests (platform-notifications-spring, GreenMail 2.1.17 as now)

- STARTTLS and 465 through a mock proxy (the one C's tunnel tests use): the mail arrives, `CONNECT` names the
  host, the proxy's Basic sign-in is sent, and a 407 gives `MAIL_OUTBOUND_REFUSED`.
- Directly, without a proxy: the connection goes to the checked address (a resolver that would return another
  address on a second lookup is not asked again).
- A metadata or internal name is refused before any byte is sent.
- A wrong host name on the certificate gives `MAIL_TLS_FAILED`, on 587 and 465.
- Port 25 refused without `mail.allow-port-25`, and the setting refused on the hosted service.
- Password, relay without a login, and `XOAUTH2` (the mock token endpoint as in 1.3.0) all over the tunnel.
- A slow server: `MAIL_TIMEOUT` for a read and for a write.
- No password, token or reply text in any log line or failure.
- `via-outbound=false`: the 1.4.0 path, with today's tests unchanged.

## 6. Answers of the design chat

1. Keep the existing `MAIL_*` codes (codes are never renamed). Widen the text of `MAIL_OUTBOUND_REFUSED`, and fix
   its user message ("It is tried again", although it is not retried) in the same change.
2. The port-25 switch is a mail setting: `platform.notifications.mail.allow-port-25`, default false, on premises only.
3. `via-outbound` stays off by default in 1.5.0.
