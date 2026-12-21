# PC-C-ITEM4 report · 1.4.0 item 4: shared pieces from the apps

Done in pull requests #113, #116 and #118, merged into `next` (`ada7770`, `8ee797f`, `0c4363a`), and #121 (this
report).

## Done

- #113: `HasPlatformCode.codeOf(Throwable)`, the first code in a cause chain (16 levels at most, a looping chain
  ends). Also `RetryAfter.waitFor(header, now, longest)`, the wait to keep, capped, and empty for none, zero or a
  past date.
- #116: `AddressGuard`.
  - Refused for every caller now:
    - `metadata.azure.com` always;
    - `192.0.0.0/24` and `240.0.0.0/4` unless internal addresses are allowed.
  - `AddressGuard.forInstallation(installation, internalHosts)` allows internal addresses for hosts named one by one:
    - by name only, never by a written address;
    - never on the hosted service;
    - never the machine itself: `localhost` may not be named, and a named host that resolves to a loopback address is
      refused.
  - Every existing constructor and call is unchanged.
- #118: `SafeText.url`, the loggable form of a configured URL.
  - Kept: scheme, host, port and path.
  - Removed: the user part, the query, the fragment, and any path segment of 16 or more characters mixing letters and
    digits.
- #121: new modules `platform-web` and `platform-web-spring`, in the BOM.
  - `CsvCells`: a cell that starts with `= + - @`, a tab or a carriage return gets a leading `'`.
  - The request size limit:
    - `platform.web.max-request-body` (2 MB) for every body that is not a file;
    - `platform.web.max-file-body` (100 MB) for the file types in `platform.web.exempt-types`, so no body is unlimited;
    - the refusal is HTTP 413 with `WEB_REQUEST_TOO_LARGE`, through the app's own error handling;
    - wrong settings stop the start with `WEB_SETTINGS_INVALID`.
- `ProxyTunnel` was designed with D, who built it (PR #122). I looked at it.

## Proofs

- Tests:
  - `CodeOfTest` 5, `RetryAfterTest` 4, `AddressGuardHostsTest` 9, `SafeUrlTest` 4;
  - `CsvCellsTest` 5, `RequestBodyLimitFilterTest` 8, `WebWiringTest` 6, the analyzer registration 2;
  - the users of the guard (integration, notifications and identity), the catalogue, the API record, the app check and
    the product-name guard.
- Looks:
  - A passed #113, #116 and #118. D also passed #113 and #116, and the loopback fix after the design chat's ruling.
  - A's should on #121 (a file type was unlimited) and its three notes are done in one fix commit.
- verify was green on each merged head.

No other product's name or behaviour in code.
