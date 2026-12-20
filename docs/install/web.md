# Web pieces: install guide for IT and app developers

**Needs:** Spring Boot 4.2 and Java 21 in the app (`docs/design/platform-baseline.md`), a servlet app with Spring MVC.

Two small pieces every app with a web API needs: a size limit for request bodies that are not files, and CSV cells
that a spreadsheet will not read as a formula.

## 1. Request size limit (`platform-web-spring`)

Every request body that is not a file is limited, whatever endpoint it is for and whether or not the caller announced
its length:

- a body whose announced length (`Content-Length`) is over the limit is refused before it is read;
- a body sent without a length, or with a wrong one, is refused as soon as more than the limit has been read.

A body of a file type (the content types in `exempt-types`) has the larger `max-file-body` instead. The caller
chooses the content type, so no body is ever unlimited. **An endpoint for files sets its own, smaller limit** (for
example `spring.servlet.multipart.max-file-size`, or a check of the size it reads).

| Property | Default | |
|---|---|---|
| `platform.web.max-request-body` | `2MB` | the largest body that is not a file; at least one byte |
| `platform.web.max-file-body` | `100MB` | the largest body of a file type; at least `max-request-body` |
| `platform.web.exempt-types` | `multipart/*,application/pdf` | content types that are files: `type/subtype`, or `type/*` for every subtype. Setting it **replaces** the list; empty makes no type a file; `*/*`, `application/*` and `text/*` are refused (they would take in JSON and plain text) |

A wrong setting stops the start with `WEB_SETTINGS_INVALID`, and the start-up message names every setting that is wrong.

The refusal is **HTTP 413** with the code `WEB_REQUEST_TOO_LARGE`:

- **Before the body is read** the filter hands a `RequestTooLargeException` to the app's `handlerExceptionResolver`, so
  the app's own `@ExceptionHandler` answers in the app's error format (`{"code","message","reference","details"}`,
  `docs/design/error-codes.md`). With no resolver, or when none handles it, the answer is a bare 413.
- **While the body is read** the read throws `RequestTooLargeException`. Spring MVC may wrap it (for example in
  `HttpMessageNotReadableException`), so the app's handler finds the code with `HasPlatformCode.codeOf(failure)`
  and answers 413. **Otherwise Spring answers 400.**

The limit runs after sign-in (`@Order(Ordered.LOWEST_PRECEDENCE - 10)`). An app that needs another rule defines its
own `RequestBodyLimitFilter` bean, which takes the place of the platform's.

**Form bodies.** A body of `application/x-www-form-urlencoded` that the app reads as request parameters is read by the
web server itself, not through this limit. The server's own setting limits it (Tomcat:
`server.tomcat.max-http-form-post-size`, 2 MB by default).

## 2. CSV cells (`platform-web`)

`CsvCells.quoted(value)` gives a quoted cell, with inner quotes doubled. `CsvCells.neutralise(value)` gives the value
alone. A spreadsheet reads a cell that starts with `=`, `+`, `-` or `@` as a formula, even inside quotes, and some
read one that starts with a tab or a carriage return the same way. Such a cell, after any leading spaces, gets a
leading `'` so it is shown as text. Use it for every cell of a CSV export that holds text someone else wrote. JSON
needs none of this.
