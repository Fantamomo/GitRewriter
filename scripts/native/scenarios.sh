# Scenarios that cover git-rewriter's commands and features on a copy of the playground.
# Source it after defining `launch <args...>` (runs git-rewriter once), `root` and `work`.
# trace.sh runs them on the JVM to record native-image metadata; smoke.sh runs them on the
# native binary to check that the metadata is complete.

# A fresh copy of the deterministic playground repository in $work/pg, which becomes the cwd.
reset() {
  cd "$work"
  rm -rf -- "$work/pg"
  mkdir -p -- "$work/pg"
  cp "$root/playground/reset.sh" "$work/pg/reset.sh"
  bash "$work/pg/reset.sh" >/dev/null
  cd "$work/pg"
}

# rewriter <expected-exit-code> <args...>
rewriter() {
  local expected="$1"; shift
  local code=0
  launch "$@" >"$work/output" 2>&1 || code=$?
  if [[ "$code" != "$expected" ]]; then
    cat "$work/output" >&2
    echo "scenario failed: 'git-rewriter $*' exited with $code, expected $expected" >&2
    exit 1
  fi
}

# expect_output <text>: the last rewriter call printed <text>.
expect_output() {
  if ! grep -qF -- "$1" "$work/output"; then
    cat "$work/output" >&2
    echo "scenario failed: output does not contain '$1'" >&2
    exit 1
  fi
}

run_scenarios() {
  reset
  printf 'Alice New <alice@new.example> <alice@example.com>\nBob <bob@new.example> Bob Builder <bob@old-company.com>\n' > mailmap
  cat > config.yml <<'EOF'
version: 1
repository: repo
input:
  branches: main
rules:
  - name: remove-logs
    if:
      conditions:
        - field: path
          glob: '**/*.log'
    action:
      type: remove-path
      glob: '**/*.log'
output:
  type: branch
  name: rewritten
options:
  log-level: debug
  log-file: trace.log
EOF
  printf 'version: 1\nrules: [ { action: { type: nope } } ]\n' > broken.yml

  rewriter 0 --help
  expect_output "Usage: git-rewriter"
  rewriter 2 --no-such-option
  rewriter 0 validate config.yml
  expect_output "valid"
  rewriter 2 validate broken.yml
  expect_output "unknown action 'nope'"
  rewriter 0 export --config config.yml
  expect_output "remove-logs"
  rewriter 0 export --config config.yml --export-format args --export-file args.txt
  rewriter 0 @args.txt --dry-run
  rewriter 0 repo --dry-run --verbose --log-level debug --author 'dave|bob' --since 2025-01-01 --until 2026-12-31 \
    --match any --message WIP --set-author 'Dave <dave@new.example>' --name fix-dave
  expect_output "would rewrite"
  rewriter 0 --config config.yml
  rewriter 1 repo -o out/clean --remove-path 'logs/**'   # not implemented yet: covers the error path
  rewriter 0 repo --remove-path 'logs/**' --mailmap mailmap --commit-map map.properties --no-log-file -b main --to-branch mailmapped
  rewriter 0 repo -b main --range v1.0..main --set-committer 'C <c@x>' --if-committer eve --to-branch committers
  rewriter 0 repo --up-to main --hash 8 --replace-message '^WIP' 'Work in progress' --path 'src/**' --log-file out.log
  rewriter 0 repo --drop --if-message '^WIP$' --set-author 'Z <z@x>' --if-match any --if-author carol \
    --no-backup --no-remove-empty-commits --commit-map out/map.yaml
  reset
  rewriter 0 repo --in-place --remove-path 'config/secrets.env' --drop --if-author eve
  expect_output "rewrote"
  # Only the rewritten branches and tags: the backups in refs/original/* keep the old commits.
  local authors
  authors="$(git -C repo log --branches --tags --format=%ae)"
  if [[ "$authors" == *eve@example.com* ]]; then
    echo "scenario failed: in-place rewrite kept Eve's commits" >&2
    exit 1
  fi
  cd "$work"
}
