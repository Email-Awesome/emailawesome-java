# Changelog

All notable changes to this project are documented here. Format: Keep a Changelog; versioning: SemVer.

## [Unreleased]

## [0.1.0] - 2026-12-17

First release.

- Async validation with a callback (single and bulk up to 200 emails, recommended), `validations().get`,
  `Callbacks.parse` and `isFinal`.
- Lists: upload, get, export link and streamed download.
- Realtime validation and account status.
- Typed errors, safe-operation retries with backoff, timeouts, and redaction of API keys and email addresses.
- README, Javadoc and an opt-in live smoke suite (`./mvnw -Psmoke verify`).
