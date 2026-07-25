Branch naming:
- main — protected, always deployable (production)
- dev — staging integration branch, gated by CI (tests + build); no automatic deploy yet
- feat/<scope>-<short> — new features (e.g. feat/phase-3-ban-blacklist)
- fix/<scope>-<short> — bug fixes
- chore/<scope>-<short> — tooling, dependency bumps, non-feature maintenance
- refactor/<scope>-<short> — internal restructuring with no behavior change
- docs/<short> — documentation-only changes

Commit messages:
Conventional Commits: type(scope): short description
Types in use: feat, fix, refactor, chore, docs, style, test
Example: feat(auth): add login endpoint

Workflow:
- Branch off dev (or main if dev is currently caught up) for new work
- Open an MR into dev first — CI runs tests + build on every push to dev
- Once dev is green and reviewed, open an MR promoting dev into main
- main is production; merging to main deploys live

Merge Requests:
- MR for issue
- minimum 1 approval
- Pipeline must pass
