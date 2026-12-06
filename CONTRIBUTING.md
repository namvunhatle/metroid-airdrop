# Contributing

## Commit convention

[Conventional Commits](https://www.conventionalcommits.org/): `type(scope): imperative summary`

- `type` (lowercase): `feat`, `fix`, `ci`, `build`, `docs`, `chore`, `refactor`
- `scope` (optional): `kernel`, `userspace`, `android`, `ci`, `owly`, `readme`, ...
- subject: imperative mood, no trailing period, at most 72 characters
- body (optional): wrapped at 72 columns, explains why

Example: `fix(owly): reuse restored source dir instead of re-cloning`

## License of contributions

Patches under `kernel/patches/` are contributed under **GPL-2.0-only**, since they modify Qualcomm's GPL-2.0 WLAN
driver. Patches under `userspace/patches/` that touch `owly` are contributed under **GPL-3.0-only**, since OWL is
GPL-3.0. Code we write ourselves (scripts, tools, the Android app) stays MIT. See `kernel/LICENSE.md`,
`userspace/LICENSE.md` and `LICENSE`.

## Before sending a change
Kernel changes must keep `kernel/scripts/verify_abi.sh` passing (CI runs it). Never commit Nothing/Qualcomm binaries,
device logs, packet captures or anything that identifies a device or network.
