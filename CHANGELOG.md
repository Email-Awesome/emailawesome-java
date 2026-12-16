# Changelog

All notable changes to this project are documented here. Format: Keep a Changelog; versioning: SemVer.

## [Unreleased]

- Security: Jackson (`jackson-databind`, `jackson-core`) updated from 2.18.4 to 2.18.13, which has no known vulnerabilities in the OSV database; 2.18.4 had 13 in `jackson-databind` and 4 in `jackson-core`.
- README: examples no longer print email addresses, rejected entries or download links; the callback example handles a final status with no verdict and says `PENDING` is not a verdict; the smoke section notes that a run leaves its synthetic data in the smoke account with no cleanup.
- Smoke suite: refuses to run without `EMAIL_AWESOME_BASE_URL` and `EMAIL_AWESOME_API_KEY`, with a non-https URL, or against the production host; the base URL is never defaulted; ids must be non-empty and a null balance is allowed.
- Breaking (before the 0.1.0 release): the public surface is sealed. The module `com.emailawesome.sdk` exports only `com.emailawesome.sdk`, `com.emailawesome.sdk.model` and `com.emailawesome.sdk.errors`; the `internal` package is not API. The public `fromWire` factories on the result models are removed: results come only from client calls and `Callbacks.parse(...)`. The internal model accessor can no longer be registered from outside the SDK.
- Breaking (before the 0.1.0 release): `ValidationList.getStatus()` now returns `ValidationStatus` (the open value class, unknown values kept raw) instead of `String`, matching `ValidationListDetails.getStatus()`. Use `getStatus().raw()` for the text.
- Download links: every query value of four or more characters is redacted from errors, including trivial ones such as a host name; shorter values are not.
- Redaction: overlapping secret matches now merge into a single `[REDACTED]` (no leaked tail, independent of secret order).
- Redaction: a literal `[EMAIL]` or `[REDACTED]` already present in server text is protected like an inserted one.
- Download links: each query value is redacted in five forms: as written, percent-decoded, form-decoded (`+` as a space, `%2B` as `+`), percent-decoded with every `+` as a space, and its encodeURIComponent form. A malformed `%` escape is decoded leniently (left as is) and no longer refuses the link or blanks the error body.
- Download links: when a link-host error body is cut at 64 KiB, the final partial token is dropped so a secret or email prefix is unlikely to leak (a body with no separator is kept as is; a secret form that itself contains a separator can still leave a prefix).
- Nesting: a 2xx body or a callback body nested deeper than 100 levels (objects and arrays together; depth 100 is accepted, 101 is malformed) is a malformed response (base `ApiException`) or a `CallbackParseException`, with no cause and no body echo. `Callbacks.parse(Map)` follows the same 100-level rule (it replaces the earlier 64-level limit); self-referencing structures are still rejected. The check is iterative and linear in distinct containers.
- Lists: `total_emails` and every `email_metrics` and `validation_email_metrics` count must be an integer by value within the 32-bit range (`10.0` and `1e1` are accepted); a fraction, string, boolean, array, object or out-of-range number is a malformed response on `get` and `upload`. Counts are no longer truncated.
- Retry-After: a resolved 29 February that does not exist after the RFC 850 century roll-back is absent (never clamped), and the remaining time is rounded up from the full-precision difference.
- Download links: a non-2xx error body is read with the download idle timeout; on any read failure (reset, stall, a failed read past the 64 KiB cap) the status-mapped exception is kept with the text read so far, its final partial token dropped, instead of a blank body or a connection or timeout error. 2xx downloads still raise transport errors.

## [0.1.0]

- First release of the Java SDK: async validation with a callback (recommended), async bulk (up to 200 emails),
  callback parsing, list upload, status, export link and download, realtime validation, account status.
- README with the documented section order, and an opt-in live smoke suite (`./mvnw -Psmoke verify`).
