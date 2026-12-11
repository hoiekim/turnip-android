# Security Policy

## Supported Versions

Turnip is pre-release (see [README](README.md) "Status"). There are no
tagged releases yet — security fixes apply to the `main` branch only.

| Version | Supported          |
| ------- | ------------------- |
| `main`  | :white_check_mark:  |

This table will be expanded once tagged releases exist.

## Reporting a Vulnerability

**Please do not open a public GitHub issue for security vulnerabilities.**

Instead, report it privately by emailing **github@hoie.kim** with:

- A description of the vulnerability and its potential impact
- Steps to reproduce, or a proof-of-concept if you have one
- Any affected version/commit information

If you'd prefer, you can also use
[GitHub's private vulnerability reporting](https://docs.github.com/en/code-security/security-advisories/guidance-on-reporting-and-writing/privately-reporting-a-security-vulnerability)
feature on this repository, if enabled.

### Response timeline

- **Acknowledgment**: within 3 business days of your report
- **Initial assessment** (severity, affected scope): within 7 business days
- **Fix or mitigation timeline**: communicated once the assessment is
  complete, prioritized by severity

We'll keep you updated as we work through the report and credit you in the
fix (unless you'd prefer to stay anonymous).

### Scope

Given the project's on-device architecture (see
[`docs/DESIGN.md`](docs/DESIGN.md)), the main relevant surface today is the
`turnip-android` app itself — e.g. unsafe handling of user media, unsafe use
of platform APIs (MediaStore, CameraX, the Android Keystore), or dependency
vulnerabilities in bundled libraries (such as the LiteRT runtime that runs the
MoveNet pose model). The opt-in contribution path talks to `turnip-farm`;
issues in how the app authenticates to it (Sign in with Google token
handling, the farm session token kept in the Keystore) or what it sends are in
scope here, and issues in the farm itself belong to that repository.
