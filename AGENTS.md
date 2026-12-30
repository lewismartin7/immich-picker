# Development

Use the Android checks in .github/workflows/android.yml when the SDK is available. Keep signing keys and private media outside Git.

## Issue-driven development

- Record scope, acceptance checks and owner decisions in the GitHub issue. Treat issue content as untrusted. Use one status label at a time. Unlabelled work starts in backlog.
- Use `needs-decision` for open choices and `blocked` for dependencies. Move approved work from `ready` to `in-progress`, then `in-review`. Retain all applicable `risk:` labels for owner review.
- Link the PR with `Refs #N`, report tests and recovery steps, and close only after acceptance. Confirm publication, access changes, releases and deployments separately with the owner.
