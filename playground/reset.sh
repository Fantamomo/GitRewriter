#!/usr/bin/env bash
# Creates (or re-creates) the test repository playground/repo and deletes playground/out.
# Everything is deterministic: fixed identities, dates and contents, so every reset
# produces exactly the same commit ids. Safe to run any time, also after in-place rewrites.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$here/repo"
out="$here/out"

rm -rf -- "$repo" "$out"
mkdir -p -- "$repo" "$out"
cd -- "$repo"

# Ignore the user's git config (signing, hooks, default branch, ...).
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1

ALICE="Alice Admin|alice@example.com"
BOB="Bob Builder|bob@old-company.com"
BOB_LOWER="bob|bob@old-company.com"
CAROL="Carol Coder|carol@example.com"
DAVE="dave|dave@localhost"
EVE="Eve Integrator|eve@example.com"

# as <author> <date> [<committer> [<committer date>]] -- <git args...>
as() {
  local author="$1" date="$2"; shift 2
  local committer="$author" cdate="$date"
  if [[ "$1" != "--" ]]; then committer="$1"; shift; fi
  if [[ "$1" != "--" ]]; then cdate="$1"; shift; fi
  shift # --
  GIT_AUTHOR_NAME="${author%%|*}" GIT_AUTHOR_EMAIL="${author#*|}" GIT_AUTHOR_DATE="$date" \
  GIT_COMMITTER_NAME="${committer%%|*}" GIT_COMMITTER_EMAIL="${committer#*|}" GIT_COMMITTER_DATE="$cdate" \
    git "$@"
}

# commit <author> <date> <message> [<committer> [<committer date>]]
commit() {
  local author="$1" date="$2" msg="$3"; shift 3
  git add -A
  as "$author" "$date" "$@" -- commit -q --allow-empty -m "$msg"
}

git init -q -b main

# --- main, part 1 ------------------------------------------------------------
printf '# Demo App\n\nA small app to test history rewriting.\n' > README.md
printf '*.tmp\n' > .gitignore
commit "$ALICE" 2025-01-10T09:00:00+01:00 "Initial commit"

mkdir -p src
printf 'from util import greet\n\nprint(greet("world"))\n' > src/app.py
printf 'def greet(name):\n    return "Hello " + name\n' > src/util.py
commit "$ALICE" 2025-01-12T14:30:00+01:00 "Add app skeleton"

printf 'def greet(name):\n    return "Hello " + name\n\ndef shout(text):\n    return text.upper()\n' > src/util.py
commit "$BOB" 2025-02-03T10:15:00+01:00 "Add helper functions"

mkdir -p config
printf 'DB_USER=demo\nDB_PASSWORD=FAKE-not-a-real-password\nAPI_KEY=FAKE-0000-1111\n' > config/secrets.env
commit "$BOB" 2025-02-04T16:45:00+01:00 "Add config"

mkdir -p logs
printf '[debug] starting\n[debug] user=demo password=FAKE-not-a-real-password\n' > logs/debug.log
commit "$DAVE" 2025-02-20T23:59:00+00:00 "WIP"

mkdir -p docs
printf '# Guide\n\nRun `python src/app.py`.\n' > docs/guide.md
printf '# Release notes\n\n## 1.0\n- first release\n' > "docs/release notes.md"
commit "$ALICE" 2025-03-01T11:00:00+01:00 "Add documentation

Adds a user guide and release notes.
The file name with a space is intentional."

git tag v1.0   # lightweight tag

# --- feature/login (merged later) --------------------------------------------
git switch -q -c feature/login
printf 'def login(user, pasword):\n    return user == "demo"\n' > src/login.py
commit "$CAROL" 2025-03-05T09:30:00+01:00 "Add login form"

printf 'def login(user, password):\n    return user == "demo"\n' > src/login.py
commit "$CAROL" 2025-03-07T10:00:00+01:00 "fix typo"

printf '[debug] login attempt user=demo\n' > logs/login.log
commit "$CAROL" 2025-03-08T18:20:00+01:00 "WIP: debug login"

# --- main, part 2 ------------------------------------------------------------
git switch -q main
printf 'from util import greet, shout\n\nprint(shout(greet("world")))\n' > src/app.py
commit "$BOB" 2025-03-06T08:00:00+01:00 "Refactor app

Signed-off-by: Bob Builder <bob@old-company.com>" "$EVE" 2025-03-09T12:00:00+01:00   # author != committer

as "$ALICE" 2025-03-10T15:00:00+01:00 -- merge -q --no-ff -m "Merge branch 'feature/login'" feature/login

mkdir -p data
printf '\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x06\x00\x00\x00\x1f\x15\xc4\x89' > data/logo.png
head -c 262144 /dev/zero | tr '\0' 'x' > data/big.txt
commit "$BOB" 2025-04-01T09:00:00+02:00 "Add logo and sample data"

printf 'DB_USER=demo\nDB_PASSWORD=FAKE-still-not-real\nAPI_KEY=FAKE-2222-3333\n' > config/secrets.env
commit "$DAVE" 2025-06-15T03:12:00+00:00 "update secrets"

git mv src/util.py src/utils.py
sed -e 's/from util /from utils /' src/app.py > src/app.py.new && mv src/app.py.new src/app.py
git rm -q logs/debug.log
commit "$ALICE" 2025-07-01T10:00:00+02:00 "Rename util module, remove debug log"

as "$ALICE" 2025-07-01T10:05:00+02:00 -- tag -a v1.1 -m "Release 1.1"   # annotated tag

# --- hotfix (from v1.0, never merged) ----------------------------------------
git switch -q -c hotfix v1.0
printf 'from util import greet\n\nif __name__ == "__main__":\n    print(greet("world"))\n' > src/app.py
commit "$DAVE" 2025-03-15T22:00:00+00:00 "Hotfix: crash on start"

# --- experiment (from main, never merged) ------------------------------------
git switch -q -c experiment main
printf 'def fast_greet(name):\n    return f"Hi {name}"\n' > src/fast.py
commit "$EVE" 2026-01-05T13:00:00+01:00 "Try new algorithm"
commit "$EVE" 2026-01-06T13:00:00+01:00 "WIP"   # empty commit

# --- main, part 3 ------------------------------------------------------------
git switch -q main
printf '# Demo App\n\nA small app to test history rewriting.\n\nSee docs/guide.md.\n' > README.md
commit "$CAROL" 2026-02-01T09:00:00-05:00 "Update README"

printf '1.2.0\n' > VERSION
commit "$BOB_LOWER" 2026-03-01T17:00:00+01:00 "Bump version to 1.2.0"

git gc -q --prune=now

echo "Test repository ready: $repo"
echo
git log --graph --all --date=short --format='%h %ad %<(14,trunc)%an %s%d'
