# Security policy

## Reporting a vulnerability

Use GitHub's private vulnerability reporting: open the **Security** tab of this repository and choose
**Report a vulnerability**. Do not open a public issue for a security problem, and do not attach secrets, keys or
personal data.

This is a small experimental project maintained in spare time; expect a best-effort reply, not a deadline.

## Scope

In scope:

- the patched `qca_cld3` WLAN driver and kernel patches (`kernel/`)
- the AWDL/AirDrop userspace stack and tools (`userspace/`, `tools/`)
- the Android app and its packaging (`android/`)
- CI workflows and release artifacts

Out of scope:

- Nothing's OS, Qualcomm firmware, or the stock kernel
- issues that require a rooted device and that the stock firmware also has
- denial of service from running the experimental driver in an unsupported configuration

Reports about third-party components are best sent to their own projects. Do not include proprietary binaries
(`mosey_server`, `libmosey_daemon_ffi.so`, vendor apps) in a report.
