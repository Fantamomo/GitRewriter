# Playground

A test repository to try the rewriter on.

```sh
./playground/reset.sh        # create or reset playground/repo, empty playground/out
```

Reset deletes `playground/repo` and `playground/out` and builds the repository again,
so it also undoes in-place rewrites. Identities, dates and contents are fixed: after
every reset the commit ids are the same (`main` is always `094821d`).

## Run the rewriter on it

```sh
./kotlin run -- playground/repo [options]
./kotlin run -- playground/repo --author dave --drop --dry-run
./kotlin run -- playground/repo -o playground/out/clean --remove-path 'logs/**'
```

## What's inside

```
* 094821d 2026-03-01 bob            Bump version to 1.2.0 (main)
* 8120893 2026-02-01 Carol Coder    Update README
| * 52c0986 2026-01-06 Eve          WIP (experiment, empty commit)
| * c3841c0 2026-01-05 Eve          Try new algorithm
|/
* cfaac00 2025-07-01 Alice Admin    Rename util module, remove debug log (tag: v1.1, annotated)
* adb24c6 2025-06-15 dave           update secrets
* 05549f6 2025-04-01 Bob Builder    Add logo and sample data
*   2a0ed54 2025-03-10 Alice Admin  Merge branch 'feature/login'
|\
| * 72dc58f 2025-03-08 Carol Coder  WIP: debug login (feature/login)
| * 3eca67e 2025-03-07 Carol Coder  fix typo
| * 59e9d4a 2025-03-05 Carol Coder  Add login form
* | a1bcb53 2025-03-06 Bob Builder  Refactor app (committed by Eve)
|/
| * 1b34c07 2025-03-15 dave         Hotfix: crash on start (hotfix, unmerged)
|/
* 60c51b2 2025-03-01 Alice Admin    Add documentation (tag: v1.0, lightweight)
* 83b37ed 2025-02-20 dave           WIP
* 35c0c51 2025-02-04 Bob Builder    Add config
* bd1bc4b 2025-02-03 Bob Builder    Add helper functions
* 01d9e07 2025-01-12 Alice Admin    Add app skeleton
* e4711d1 2025-01-10 Alice Admin    Initial commit
```

| To test | Use |
|---|---|
| Change author / e-mail | Bob uses `bob@old-company.com`, once with name `bob`; dave uses `dave@localhost` |
| Several author rules in one run | Bob → new e-mail, dave → real name |
| Author ≠ committer | `Refactor app`: author Bob, committer Eve, different dates |
| Remove a file from history | `config/secrets.env` (added, then changed), `logs/*.log` (one later deleted) |
| Paths with spaces, renames, binaries | `docs/release notes.md`, `src/util.py` → `src/utils.py`, `data/logo.png`, `data/big.txt` (256 KiB) |
| Message rewriting | `WIP`, `WIP: debug login`, `fix typo`, multi-line body, `Signed-off-by` trailer |
| Drop commits | the `WIP` commits, including an empty one on `experiment` |
| Merge commits | `Merge branch 'feature/login'` |
| Input selection | branches `main`, `feature/login`, `hotfix`, `experiment`; tags `v1.0`, `v1.1` |
| Time scope | commits from 2025-01 to 2026-03, time zones +01:00, +02:00, +00:00, −05:00 |
| Commit range scope | e.g. `--range v1.0..v1.1` |

All passwords and keys in the repository are fake.
