# Contributing

## Commit convention

[Conventional Commits](https://www.conventionalcommits.org/): `type(scope): imperative summary`

- `type` (lowercase): `feat`, `fix`, `ci`, `build`, `docs`, `chore`, `refactor`
- `scope` (optional): `kernel`, `userspace`, `android`, `ci`, `owly`, `readme`, ...
- subject: imperative mood, no trailing period, at most 72 characters
- body (optional): wrapped at 72 columns, explains why

Example: `fix(owly): reuse restored source dir instead of re-cloning`

## Pull requests

- Title must follow Conventional Commits (`type(scope): summary`): the `pr-title` workflow checks every pull request.
- One branch per change. Do not merge `main` into your branch to resolve conflicts; rebase or ask.
- Merge is squash-only, so the PR title becomes the commit on `main`.
- Fill the PR template: summary, `Closes #<issue>`, and how it was verified (CI run URL or on-device result).

## Issues and labels

- Every bug, feature and planned task gets an issue. A plan that is "for later" lives in an issue, not in chat.
- Labels: `bug`, `enhancement`, `documentation`, `chore`; `area:kernel`, `area:userspace`, `area:android`, `area:ci`;
  plus `performance`, `good first issue`, `help wanted`, `blocked`.
- `.github/labels.yml` is the source of truth; `sync-labels` applies it to the repository on `main`.

## Before sending a change
Kernel changes must keep `kernel/scripts/verify_abi.sh` passing (CI runs it). Never commit Nothing/Qualcomm binaries,
device logs, packet captures or anything that identifies a device or network.
