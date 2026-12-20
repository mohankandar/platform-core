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

## Also changed

- `platform-errors`: `SafeText` removes the role ID and secret ID of a Vault login, by name and, under a Vault name, by their
  UUID form.
- `platform-monitoring`: `DiagnosticBundle.Inputs` has a last component `leftOutSources`; its 5-argument constructor stays. (An app that
  deconstructs `Inputs` with a record pattern adds one component.)
- SMTP through `platform.outbound.*` moved to 1.5.0.
- Build only: GreenMail 2.1.17, maven-surefire-plugin 3.7.0.
