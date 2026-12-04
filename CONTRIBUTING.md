# Contributing

## Commit convention

[Conventional Commits](https://www.conventionalcommits.org/): `type(scope): imperative summary`

- `type` (lowercase): `feat`, `fix`, `ci`, `build`, `docs`, `chore`, `refactor`
- `scope` (optional): `kernel`, `userspace`, `android`, `ci`, `owly`, `readme`, ...
- subject: imperative mood, no trailing period, at most 72 characters
- body (optional): wrapped at 72 columns, explains why

Example: `fix(owly): reuse restored source dir instead of re-cloning`

## Before sending a change
Kernel changes must keep `kernel/scripts/verify_abi.sh` passing (CI runs it). Never commit Nothing/Qualcomm binaries,
device logs, packet captures or anything that identifies a device or network.
