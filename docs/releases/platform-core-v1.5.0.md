# platform-core 1.5.0

**Not released yet.** Notes collected while the round is open.

**Requires Spring Boot 4.2 and Java 21.** A minor release on 1.4.0.

**No other product's name or behaviour in code.**

## Also changed

- `platform-notifications-spring`: with `platform-jobs-spring` in the app, the regular check (alerts for ongoing
  problems, due summaries, the approval links' expiry notices and clean-up) runs as the job `notifications.tick` on
  every instance, every `tick-interval` as before. **Notifications now pause after a database restore** (until the
  erase replay): neither the check nor the sender runs while the work gate's `erase-log` condition is closed, and the
  waiting messages go out when it opens. The licence does not hold them back. Without platform-jobs-spring, or with
  `platform.jobs.enabled=false`, nothing changes. `docs/install/notifications.md` section 6.
