# GitHub Actions workflow lockfile: H1 follow-up

`documentation/sdk-publishing.md` section 7 (in the email-awesome-api repository) requires a committed
GitHub Actions workflow lockfile (`.github/workflows/actions.lock`).

The lockfile is generated with `gh actions-lock` and `gh` is not available here, and the repository does
not yet exist on GitHub. It is therefore generated at H1 (before the first publish), once the repository exists on
GitHub, and committed then.

Until then every `uses:` is pinned to a full commit SHA with a version comment:

| Action | Pinned SHA | Version | Used in |
|---|---|---|---|
| actions/checkout | 3d3c42e5aac5ba805825da76410c181273ba90b1 | v7.0.1 | ci, codeql, release, smoke |
| actions/setup-java | b6effb05e454b25005698d916606bdc6ffcbf961 | v5.7.0 | ci, codeql, release, smoke |
| actions/setup-node | 949feb2413d6458794dcd2491c4babbbce0c15c1 | v7.1.0 | ci, release |
| actions/dependency-review-action | 2031cfc080254a8a887f58cffee85186f0e49e48 | v4.9.0 | ci |
| actions/attest-build-provenance | 4d101475d8b20a2381f78447822ac1eab6504dd8 | v4.2.2 | release |
| actions/upload-artifact | cf430e030ddbb5b0abf93d22962f4752f3646cd9 | v7.0.2 | release |
| actions/download-artifact | 9000827ccba6bdab643e8b6fd33ac0654aef8333 | v8.0.2 | release |
| github/codeql-action/init | 915412ff23e8b7659517e607487dbeae018f2934 | v4.39.5 | codeql |
| github/codeql-action/analyze | 915412ff23e8b7659517e607487dbeae018f2934 | v4.39.5 | codeql |

`upload-artifact` and `download-artifact` are not new third-party choices: the same SHAs are already pinned in the
`emailawesome-node` and `emailawesome-python` release workflows. CodeQL's `actions` language reuses the existing
`github/codeql-action` pins above.

## Other pins checked by `WorkflowPinsTest`

- The release and publish jobs pin the JDK patch release (`21.0.9+10.0.LTS`, the full Temurin name that
  setup-java matches exactly), and call `maven-help-plugin` and `maven-dependency-plugin` by fully qualified,
  versioned coordinates.
- `.mvn/wrapper/maven-wrapper.properties` carries `distributionSha256Sum`; the `wrapper-checksum` job in `ci.yml`
  downloads the distribution and verifies it on every run. (Value checked against a fresh download of
  `apache-maven-3.9.9-bin.zip`.)
