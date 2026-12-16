# Email Awesome Java SDK

Official Java client for the Email Awesome email validation API. It lets you check whether an email address is
deliverable, validate lists in bulk, and read your account balance, with built-in error mapping and retries.

**Async validation with a callback is the recommended, most accurate mode.** You submit an address, the API
validates it thoroughly, and posts the result to your callback URL when it is ready.

## Quick start

```java
import com.emailawesome.sdk.EmailAwesomeClient;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.Validation;

try (EmailAwesomeClient client = EmailAwesomeClient.builder().build()) {
  // The API key is read from the EMAIL_AWESOME_API_KEY environment variable.
  Validation validation =
      client
          .validations()
          .create(
              CreateValidationRequest.builder()
                  .email("jane@example.com")
                  .callback(Callback.builder().url("https://your-app.example.com/hooks/validation").build())
                  .build());
  System.out.println(validation.getId() + " " + validation.getStatus());
}
```

The call returns at once with the validation id and a pending status. The final result arrives at your callback
URL (see [Handling the callback](#handling-the-callback)).

## Install

Requires Java 11 or newer.

Maven:

```xml
<dependency>
  <groupId>com.emailawesome</groupId>
  <artifactId>emailawesome-java</artifactId>
  <version>0.1.0</version>
</dependency>
```

Gradle:

```groovy
implementation 'com.emailawesome:emailawesome-java:0.1.0'
```

## Configure

```java
import com.emailawesome.sdk.EmailAwesomeClient;
import java.time.Duration;

EmailAwesomeClient client =
    EmailAwesomeClient.builder()
        .apiKey(System.getenv("EMAIL_AWESOME_API_KEY")) // default: the same environment variable
        .baseUrl("https://api.emailawesome.com") // default
        .timeout(Duration.ofSeconds(30)) // default, per request
        .maxRetries(3) // default; 0 disables retries of safe requests
        .build();
```

The client is thread-safe and `AutoCloseable`: create one and share it. Never hard-code the API key or log it.

## Async validation with a callback (recommended)

Recommended. Most accurate result. `create` never waits for the result: it returns the validation as created.
Set `WEBHOOK_SECRET` to a random value first: the example fails fast when it is unset, and the callback handler
below checks the header against the same variable.

```java
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.Validation;
import java.util.Map;
import java.util.Objects;

Validation validation =
    client
        .validations()
        .create(
            CreateValidationRequest.builder()
                .email("jane@example.com")
                .callback(
                    Callback.builder()
                        .url("https://your-app.example.com/hooks/validation")
                        .method("POST") // default
                        .headers(
                            Map.of(
                                "x-webhook-secret",
                                Objects.requireNonNull(
                                    System.getenv("WEBHOOK_SECRET"),
                                    "WEBHOOK_SECRET is not set"))) // sent back with the callback
                        .build())
                .forceCacheRefresh(false) // true skips cached results
                .build());

// Optional: fetch the current state later by id.
Validation current = client.validations().get(validation.getId());
```

`create` is never retried, because a repeat could validate (and bill) twice. On a timeout, a network failure or a
5xx the exception reports `outcomeUnknown()`; check with your own records before submitting again.

## Async bulk

Recommended. Most accurate result. `createBulk` validates 1 to 200 emails per request. The limit is 200 emails and
the SDK does not chunk: split larger inputs yourself and call `createBulk` once per slice.

```java
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import java.util.List;

BulkValidationResult result =
    client
        .validations()
        .createBulk(
            CreateBulkValidationRequest.builder()
                .emails(List.of("jane@example.com", "john@example.com"))
                .callback(Callback.builder().url("https://your-app.example.com/hooks/validation").build())
                .build());

System.out.println(result.getAcceptedValidations().size() + " accepted");
// Entries the API rejected are in result.getRejectedValidations(); inspect them, do not print them.
```

## Handling the callback

Check the secret header against the same environment variable before you trust the body, then parse the body
with `Callbacks.parse`. It accepts a `String`, a `byte[]` or an `InputStream`. Callback header values are secrets
and are redacted from errors.

```java
import com.emailawesome.sdk.Callbacks;
import com.emailawesome.sdk.errors.CallbackParseException;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.Validation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

void handle(String header, String body) {
  final String secret = System.getenv("WEBHOOK_SECRET");
  // `header` is the value of the x-webhook-secret request header (null when absent).
  if (secret == null
      || header == null
      || !MessageDigest.isEqual(
          header.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8))) {
    return; // answer with a 401: the callback is not from us
  }
  try {
    Validation validation = Callbacks.parse(body);
    if (validation.getStatus().isFinal()) {
      EmailAddressStatus verdict = validation.getEmailAddressStatus();
      if (verdict == null) {
        // Final, but the API gave no verdict: keep the id and review it, do not guess.
        System.out.println("Validation " + validation.getId() + " finished without a verdict");
      } else if (EmailAddressStatus.VALID.equals(verdict)) {
        System.out.println("Validation " + validation.getId() + " is deliverable");
      } else {
        System.out.println("Validation " + validation.getId() + " is not deliverable");
      }
    }
  } catch (CallbackParseException e) {
    // Not a validation payload: answer with a 4xx.
  }
}
```

A `PENDING` status is not a verdict: act only on a final status, and read the email address status only when it
is not null. The example logs the validation id, never the email address.

Enum-like values (`ValidationStatus`, `EmailAddressStatus`) are open: unknown values from a newer API are kept and
available through `raw()`. Make the handler idempotent: a callback may be delivered more than once.

## Lists: upload, status, download

```java
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.UploadListRequest;
import com.emailawesome.sdk.model.ValidationList;
import com.emailawesome.sdk.model.ValidationListDetails;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

// Upload a CSV. The file is streamed, never held in memory.
ValidationList list =
    client.lists().upload(UploadListRequest.builder().file(Path.of("contacts.csv")).build());

// Status. The SDK does not poll: call this when you want the current state.
ValidationListDetails details = client.lists().get(list.getId());
System.out.println(details.getStatus() + " " + details.getProgress());

// A short-lived link to the results as CSV. Pass null (or an empty set) for all statuses.
ListExport export =
    client.lists().exportLink(list.getId(), Set.of(EmailAddressStatus.VALID, EmailAddressStatus.CATCH_ALL));
// export.getDownloadLink() is a short-lived, secret URL: fetch it, do not log it.

// Or stream the results straight to a file (or an OutputStream).
client.lists().download(list.getId(), Path.of("results.csv"), Set.of(EmailAddressStatus.VALID));
try (OutputStream out = Files.newOutputStream(Path.of("all-results.csv"))) {
  client.lists().download(list.getId(), out, null);
}
```

Uploading the same file twice raises `DuplicateListUploadException`, which carries the earlier list's id through
`earlierListId()`. `download` does not wait for the list to finish: an unfinished list exports what is available.
The API key is never sent to the download link's host.

## Realtime validation

Faster, but may be less conclusive than async validation. Use async validation when accuracy matters.

```java
import com.emailawesome.sdk.model.RealtimeMode;
import com.emailawesome.sdk.model.RealtimeResult;

RealtimeResult result = client.realtime().validate("jane@example.com", RealtimeMode.STANDARD);
System.out.println(result.getStatus() + " " + result.getClassification());

// EXTENDED allows a slower, deeper check (40 s client timeout instead of 15 s).
RealtimeResult deeper = client.realtime().validate("jane@example.com", RealtimeMode.EXTENDED);
```

The client timeout setting (the builder `timeout` option) does not apply to realtime calls: they use fixed timeouts of 15 s
(`STANDARD`) and 40 s (`EXTENDED`). Realtime calls are never retried.

## Account status

```java
import com.emailawesome.sdk.model.AccountStatus;

AccountStatus status = client.account().status();
System.out.println("Balance: " + status.getBalance());
if (status.getSubscription() != null) {
  System.out.println("Renews: " + status.getSubscription().getNextRenewalDate());
}
```

## Errors and retries

All exceptions are unchecked and extend `EmailAwesomeException`; API errors extend `ApiException`.

| Exception | Meaning |
|---|---|
| `BadRequestException` | 400: invalid input |
| `AuthenticationException` | 401/403: missing or wrong API key |
| `NotFoundException` | 404 |
| `DuplicateListUploadException` | 409: the list was already uploaded |
| `RateLimitedException` | 429; `retryAfter()` gives the suggested wait |
| `ServerException` | 5xx; a 500 is never retried |
| `TimeoutException`, `ConnectionException` | no response; `outcomeUnknown()` tells whether the request may have been processed |
| `CallbackParseException` | the callback body is not a validation |
| `ConfigurationException` | invalid client settings |

```java
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.RateLimitedException;

try {
  client.account().status();
} catch (RateLimitedException e) {
  System.out.println("Retry after " + e.retryAfter().orElse(null));
} catch (ApiException e) {
  System.out.println(e.httpStatus() + " " + e.codes() + " request " + e.requestId());
}
```

Safe requests (`get`, `exportLink`, list status, account status, downloads until the first byte) are retried up to
`maxRetries` times with backoff on connection failures, 429, 502, 503 and 504, honouring `Retry-After`. Creating validations
and uploading lists are not retried. Error messages never contain the API key or the email address.

## Versioning

The SDK follows [Semantic Versioning](https://semver.org). Changes are listed in [CHANGELOG.md](CHANGELOG.md).
Pin the exact version you tested against.

## Owners and support

Owned by the Email Awesome SDK maintainers (see [OWNERS](OWNERS) and [CODEOWNERS](CODEOWNERS)). Questions and
security reports: support@emailawesome.com (see [SECURITY.md](SECURITY.md)). Work is tracked in Jira project EMA.

## Local development

```bash
./mvnw verify            # unit tests, including the memory tests; no network needed
PRISM=1 ./mvnw verify    # also runs the contract tests against a Prism mock (needs Node 22)
```

To run a single test class or method, add `-Dsurefire.failIfNoSpecifiedTests=false`, because the build runs
several surefire executions and a `-Dtest=...` filter matches nothing in some of them:

```bash
./mvnw -o -B test -Dtest=ClientTest -Dsurefire.failIfNoSpecifiedTests=false
```

`-o` works offline once one online build has filled the local Maven repository; drop it on a fresh machine.
Check the reported test count is not zero: a filter that matches nothing otherwise looks like a pass.

The live smoke suite is excluded from `verify`. It calls a real API deployment with synthetic addresses only:

```bash
export EMAIL_AWESOME_API_KEY=...   # a dedicated non-production account; exported, never inline
export EMAIL_AWESOME_BASE_URL=...   # https URL of the non-production host to test; there is no default
./mvnw -Psmoke verify
```

Export both variables rather than typing the key inline. There is no default base URL: the suite fails fast with
a clear message when either variable is missing, when the URL is not https, or when it points at the production
host.

A smoke run leaves its synthetic validations and small uploaded lists in the smoke account; there is no cleanup
step, so use a dedicated non-production account.
