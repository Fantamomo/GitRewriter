# git-rewriter

Rewrite the history of a Git repository: change authors and committers,
edit the messages of commits, remove entire files or dirs.

## Install

Download the file for your system from the [latest release](https://github.com/Fantamomo/GitRewriter/releases/latest).

### macOS

```sh
# Apple Silicon (M1 and later): git-rewriter-macos-arm64, Intel: git-rewriter-macos-x64
curl -L -o git-rewriter https://github.com/Fantamomo/GitRewriter/releases/latest/download/git-rewriter-macos-arm64
chmod +x git-rewriter
xattr -d com.apple.quarantine git-rewriter 2>/dev/null   # allow the unsigned app to run
sudo mv git-rewriter /usr/local/bin/
```

### Linux

```sh
# x86-64: git-rewriter-linux-x64, ARM: git-rewriter-linux-arm64
curl -L -o git-rewriter https://github.com/Fantamomo/GitRewriter/releases/latest/download/git-rewriter-linux-x64
chmod +x git-rewriter
sudo mv git-rewriter /usr/local/bin/
```

### Windows

1. Download `git-rewriter-windows-x64.exe` and rename it to `git-rewriter.exe`.
2. Put it in a folder, for example `C:\Tools`.
3. Add that folder to your `PATH`:
   - Start
   - "Edit the system environment variables"
   - Environment Variables
   - `Path`
   - New
   - `C:\Tools`.
4. Or if dont want to add it to `PATH`, just save it in a folder and call it directly
5. Open a new terminal. If Windows SmartScreen warns you, click "More info" → "Run anyway".

### Does it work?

```sh
git-rewriter --help
```

* **an error**: no it does not work
* **a help message**: yup, it does work
* **something else**: you did something wrong

## Usage

```sh
git-rewriter [options] [<repository>]
```

`<repository>` if unset the current directory is used

### Examples

```sh
# Preview: which commits would change?
git-rewriter --author "old@mail.com" --set-author "New Name <new@mail.com>" --dry-run

# Replace an e-mail address in every commit
git-rewriter --set-author "New Name <new@mail.com>" --if-author "old@mail.com"
# (please keep in mind that many commits have an author and committer, the example above only changes the author)

# Remove a file that should never have been committed, from the whole history
git-rewriter --remove-path "config/secrets.env"

# Fix authors with a .mailmap file
git-rewriter --mailmap .mailmap 

# Drop all commits whose message is exactly "WIP"
git-rewriter --drop --if-message "^WIP$"
# (this also removes all changes to files in those commits)

# Write the result to a new branch instead of changing the existing one
git-rewriter -b main --remove-path "logs/**" --to-branch cleaned
```

> Take **always** a backup of the repo, **before** running any command.

### Rules

| Option| What it does|
|------------------------------------|-------------------------------------------------|
| `--set-author "Name <mail>"`| replace the author|
| `--set-committer "Name <mail>"`| replace the committer|
| `--replace-message <regex> <text>`| replace text in commit messages|
| `--remove-path <glob>`| remove files from every commit|
| `--mailmap <file>`| map names and e-mails through a `.mailmap` file|
| `--drop`| removes the commit|

To apply a rule only to some commits, put a condition after it:
* `--if-author`, `--if-committer`, `--if-message`: expects a regex
* `--if-path`: expects a glob (e.g. `*.txt`, `internal/*)
* `--if-hash`: matches commits which commits starts with the prefix given to this option 

### Scope: which commits

The scope defines all commits that are affected by the rules. By default, all commits are affected. (The `apply a rule only to some commits` can narrow the scope down, but just for that rule, and can never expand it)

`--branch <name>`, `--range <from>..<to>`, `--since <date>`, `--until <date>`,
`--author <regex>`, `--committer <regex>`, `--message <regex>`, `--path <glob>`.
Dates look like `2026-01-31` (`YYYY-MM-DD`).

> By the way, the `--branch` option can be used multiple times, and you can combine them.

### Output

Tells the program where to put the result

| Option| Result|
|------------------------|----------------------------------------------------------------|
| `--in-place` (default)| the existing branches and tags are moved to the new commits|
| `--to-branch <name>`| the result goes to a new branch (only allows one input branch)|

### Useful options

| Option| Meaning|
|---------------------------------------|-----------------------------------------------------------------------|
| `-n`, `--dry-run`| change nothing, only show what would happen|
| `-v`, `--verbose`| list every rewritten commit|
| `--no-backup`| dont keep the old refs under `refs/original/` (kept by default)|
| `--commit-map <file>`| file that maps old commit ids to new ones (default `commit-map.yaml`)|
| `--log-file <file>` / `--no-log-file`| where to write the log (default `git-rewriter.log`)|

Run `git-rewriter --help` for every option.

## Config files

Instead of long command lines, you can put everything in a YAML file:

```yaml
version: 1
repository: .

rules:
  - name: fix-my-email # name is optional, but used in logs and error messages
    if:
      conditions:
        - field: author
          regex: old@mail.com
    action:
      type: set-author
      value: New Name <new@mail.com>
  - name: remove-logs
    action:
      type: remove-path
      glob: '**/*.log'

output:
  type: in-place

options:
  dry-run: true
```

```sh
git-rewriter --config rewrite.yml             # run it
git-rewriter validate rewrite.yml             # check the file for mistakes
git-rewriter export --config rewrite.yml --export-format args   # show it as options
```

## Exit codes

* `0` success
* `1` the rewrite failed
* `2` invalid options or config
* anything else: something has gone really wrong
