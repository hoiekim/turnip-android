#!/bin/sh
set -eu

# Usage: ci_scripts/check-directory-list.sh [repo-root]
#
# Compares the package list CONTRIBUTING.md prints under "Code organization"
# against the packages that actually exist under the app's source root. The
# list is prose, so nothing ties it to the tree: adding a package renames
# nothing and breaks no build, and the sentence naming the old set stays green.
#
# Exit codes: 0 the list matches the tree, 1 it does not, 2 the check itself
# could not run.

fail() {
  echo "check-directory-list: $*" >&2
  exit 2
}

root=${1:-$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)}
doc=$root/CONTRIBUTING.md
tree=$root/app/src/main/java/com/hoiekim/turnip

[ -f "$doc" ] || fail "no CONTRIBUTING.md at $doc"
[ -d "$tree" ] || fail "no source root at $tree"

workdir=$(mktemp -d)
trap 'rm -rf "$workdir"' EXIT

# The sentence wraps across lines, so flatten the file before matching. The
# anchor phrase is the contract between the prose and this check: reword it and
# the check reports that it could not run, rather than silently passing.
anchor='named for the domain they own ('
tr '\n' ' ' <"$doc" |
  sed -n "s/.*$anchor\\([^)]*\\)).*/\\1/p" |
  grep -o '`[^`]*`' |
  tr -d '`' |
  sort >"$workdir/documented"

[ -s "$workdir/documented" ] ||
  fail "CONTRIBUTING.md has no backticked list after \"$anchor\" — update this check's anchor to match the document"

find "$tree" -mindepth 1 -maxdepth 1 -type d -exec basename {} \; |
  sort >"$workdir/actual"

[ -s "$workdir/actual" ] || fail "$tree has no packages"

undocumented=$(comm -13 "$workdir/documented" "$workdir/actual")
stale=$(comm -23 "$workdir/documented" "$workdir/actual")

if [ -z "$undocumented" ] && [ -z "$stale" ]; then
  echo "check-directory-list: CONTRIBUTING.md lists every package under com.hoiekim.turnip."
  exit 0
fi

echo "CONTRIBUTING.md's \"Code organization\" list no longer matches the source tree." >&2
[ -z "$undocumented" ] || {
  echo "  In the tree, not in the document:" >&2
  echo "$undocumented" | sed 's/^/    /' >&2
}
[ -z "$stale" ] || {
  echo "  In the document, not in the tree:" >&2
  echo "$stale" | sed 's/^/    /' >&2
}
echo "  Update the list in CONTRIBUTING.md under \"Code organization\"." >&2
exit 1
