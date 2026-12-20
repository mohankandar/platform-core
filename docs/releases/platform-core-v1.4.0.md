# platform-core 1.4.0

**Not released yet.** Notes collected while the round is open.

**Requires Spring Boot 4.2 and Java 21.** A minor release on 1.3.0.

**No other product's name or behaviour in code.**

## Behaviour change

Two security fixes change what an app does after the upgrade, as exceptions to "new settings keep today's behaviour".

| Module | Before | Now | To get the old behaviour |
|---|---|---|---|
| `platform-notifications-spring` | An app with approval types and no `ApproverCheck` bean used the recipient list as the approver list, so a person whose approver role was taken away could still decide | It does not start: `NOTIF_APPROVER_CHECK_MISSING`. Define an `ApproverCheck` | `platform.notifications.approvals.recipients-are-approvers=true` (a warning at each start) |
| `platform-monitoring-spring` | The support bundle held the settings of every imported config file whose name did not look secret | Only the app's own `application*` files in the default places, the command line and `spring.application.json`. The names of the rest are listed in `configuration-left-out.txt` | Name each file: `platform.monitoring.support-bundle.include-imports=extra.yml` |

An app whose settings file sits in an extra location (`spring.config.additional-location`, `spring.config.location`) must name that
file in `include-imports`, or support no longer sees its settings.

## New: a wrapping key per entity (`platform-crypto`, `-testkit`)

Off unless the app uses it. A `KeyScope` names a customer's own key or one entity's key; `ValueCipher`, `RecordCipher`,
`StreamCipher` and `KeyService` take it beside every 1.x call, which keeps using the customer's key. Data under an
entity's key names the entity in front of its wrapped key (`en1.<entity>.`), so another entity's data is refused before
any key is used (`CRYPTO_WRONG_ENTITY`). `rewrap` with an entity as the target moves data from the customer's key. Design:
`docs/design/entity-keys.md`.

**No return to 1.3.0 after switching on:** 1.3.0 cannot read data under an entity's key.

**Vault policies, before upgrading:**

- `platform-crypto-offboard` gets `list` on `transit/keys`. Without it, customer exit (`crypto destroy-customer-keys`)
  refuses with `CRYPTO_PERMISSION_DENIED` and destroys nothing, because it can no longer prove that no entity key is left.
- `platform-crypto-app` gets `update` on `transit/encrypt/customer-*`, for the move. It never creates a key.

Known limit: uploaded client certificates stay under the customer's key in 1.4.0.

## Also changed

- `platform-crypto`: `Unwrapped.isItemError` is also true for `CRYPTO_WRONG_ENTITY`. A call that passes a bare `null` as
  the customer to a method that now also takes a `KeyScope` no longer compiles (two overloads); cast it to `CustomerId`.

- `platform-errors`: `SafeText` removes the role ID and secret ID of a Vault login, by name and, under a Vault name, by their
  UUID form.
- `platform-monitoring`: `DiagnosticBundle.Inputs` has a last component `leftOutSources`; its 5-argument constructor stays. (An app that
  deconstructs `Inputs` with a record pattern adds one component.)
- `platform-outbound`: `ProxyTunnel.open(installation, [guard,] secrets, host, port, connectTimeout)`, a plain socket for
  protocols other than HTTP (SMTP, SFTP): the address check first, then the installation's proxy (`CONNECT host:port`
  with its Basic sign-in) or, without a proxy or for a bypassed host, directly to the checked addresses. `OUT_*` codes.
- `platform-notifications`, `-spring`: the mail server's connection follows `platform.outbound.*` when `via-outbound` is set
  (off by default): through the proxy's tunnel or straight to the checked address, STARTTLS and TLS on the configured name,
  the private CA trusted. New port `transport.SocketTransport`, new `EmailChannel` constructor, setting
  `mail.allow-port-25` (and per server; on premises only). The 1.3.0 warning "its SMTP connection follows in 1.5.0" is gone.
  `MAIL_OUTBOUND_REFUSED` is kind REFUSED now, and its message no longer says it is tried again.
- Build only: GreenMail 2.1.17, maven-surefire-plugin 3.7.0.
