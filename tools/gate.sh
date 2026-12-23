#!/usr/bin/env bash
# Merge gate: cheap, mechanical checks run before any branch (worker or not) is merged.
#
#   tools/gate.sh            check the working tree (tracked and untracked, non-ignored files)
#   tools/gate.sh --update   accept the current state as the new baseline (review the diff of
#                            tools/gate/ in the commit: every widening is deliberate and visible)
#   tools/gate-selftest.sh   prove in a throwaway worktree that each check still fails when it should
#
# It fails when a change adds a dependency, an Android permission or an exported component,
# opens a network connection outside net/Net.kt, logs outside debug builds, exposes Java to
# web pages, uses `!!` in core/ (strings and comments aside), or grows a source file past its
# line budget (a new file: 400 lines). A ratchet (tools/gate/patterns.re, counts in
# patterns.txt) keeps app code and layouts from adding more patterns that bypass Material 3,
# the shared helpers or Kotlin's null safety. In a worker's worktree the protected paths
# (tools/gate/owned.txt) must stay as they are unless GATE_OWNED_OK=1.
set -uo pipefail
cd "$(dirname "$0")/.."
G=tools/gate; fail=0
command -v gawk >/dev/null || { echo "gate requires GNU awk" >&2; exit 2; }
bad() { echo "GATE: $*"; fail=1; }
INV=$(mktemp); trap 'rm -f "$INV"' EXIT
# One inventory for every check, so an untracked file cannot slip past any of them.
git ls-files -z --cached --others --exclude-standard | sort -zu |
  while IFS= read -r -d '' f; do [ -f "$f" ] && printf '%s\n' "$f"; done > "$INV"
pick() { grep -E "$1" "$INV"; }
each() { xargs -r -d '\n' "$@"; }

deps() { pick '\.gradle\.kts$' | each grep -hoE '^\s*(implementation|api|compileOnly|runtimeOnly|testImplementation|testRuntimeOnly|androidTestImplementation)\(.*' | sed 's/^ *//' | sort -u; }
manifests() { pick '^app/src/[^/]+/AndroidManifest\.xml$'; }
perms() { manifests | each grep -ohE 'uses-permission[^>]*android:name="[^"]+"' | sed 's/.*name="//;s/"$//' | sort -u; }
# "type name permission" of each exported component, so a swapped component fails like a new one.
exported() { manifests | each perl -0777 -ne 'while (/<(activity|activity-alias|service|receiver|provider)\b([^>]*)>/g) { my ($t, $a) = ($1, $2);
  next unless $a =~ /android:exported="true"/; my ($n) = $a =~ /android:name="([^"]+)"/; my ($p) = $a =~ /android:permission="([^"]+)"/;
  print "$t $n ", ($p // "-"), "\n" }' | sort -u; }
# The vendored OCR engine (third_party/quesel-ocr) is upstream code, copied unmodified: no budget.
sizes() { pick '\.(kt|kts|py|sh|cpp)$' | grep -v '^third_party/quesel-ocr/' | each wc -l | grep -v ' total$' | sed -E 's/^ *([0-9]+) +/\1 /' | sort -k2; }
# Per app Kotlin file or layout: "name count file" for each pattern of patterns.re that matches.
patterns() { pick '^app/.*\.kt$|^app/src/main/res/layout/.*\.xml$' | each gawk '
  BEGIN { while ((getline l < "tools/gate/patterns.re") > 0) { i = index(l, "|"); n[++k] = substr(l, 1, i - 1); r[k] = substr(l, i + 1) } }
  FNR == 1 && NR > 1 { flush(prev) } { prev = FILENAME; for (j = 1; j <= k; j++) if ($0 ~ r[j]) c[j]++ }
  function flush(f,  j) { for (j = 1; j <= k; j++) if (c[j]) print n[j], c[j], f; delete c }
  END { if (prev != "") flush(prev) }' | sort -k3,3 -k1,1; }

if [ "${1:-}" = "--update" ]; then
  deps > $G/deps.txt; perms > $G/permissions.txt; exported > $G/exported.txt
  # Budget: current size plus 5 % (at least 20 lines) of headroom.
  sizes | awk '{ b = int($1 * 1.05); if (b < $1 + 20) b = $1 + 20; sub(/^[0-9]+ /, ""); print b, $0 }' > $G/budget.txt
  patterns > $G/patterns.txt
  echo "gate baseline updated"; exit 0
fi

d=$(comm -13 $G/deps.txt <(deps)); [ -n "$d" ] && bad "new dependency: $d"
p=$(comm -13 $G/permissions.txt <(perms)); [ -n "$p" ] && bad "new permission: $p"
e=$(comm -13 $G/exported.txt <(exported)); [ -n "$e" ] && bad "new or changed exported component: $e"

# Network: only net/Net.kt opens connections (java.net.Socket, not SocketTimeoutException).
n=$(pick '\.kt$' | grep -v '/net/Net\.kt$' | each grep -nE 'openConnection\(|java\.net\.Socket([^A-Za-z]|$)|DatagramSocket|HttpsURLConnection\(|okhttp'); [ -n "$n" ] && bad "network outside Net.kt:
$n"
j=$(pick '\.kt$' | each grep -n 'addJavascriptInterface'); [ -n "$j" ] && bad "Java exposed to web pages:
$j"

# Logging: android.util.Log only in debug builds (BuildConfig.DEBUG on the line or within the 6 above).
l=$(pick '^app/.*\.kt$' | each gawk '{ l[FNR % 8] = $0 }
  /(android\.util\.)?Log\.(v|d|i|w|e|wtf)\(/ { ok = 0; for (k = FNR; k >= FNR - 6 && k > 0; k--) if (l[k % 8] ~ /BuildConfig\.DEBUG/) ok = 1
    if (!ok) print FILENAME ":" FNR ": " $0 }'); [ -n "$l" ] && bad "logging outside debug builds:
$l"

# core/ has no `!!`; strings, chars and comments are blanked first so test
# data such as "not base64 !!" does not count.
b=$(pick '^core/.*\.kt$' | each perl -0777 -ne '
  s{("""(?s:.*?)"""|"(?:\\.|[^"\\\n])*"|'\''(?:\\.|[^'\''\\\n])+'\''|/\*(?s:.*?)\*/|//[^\n]*)}{ (my $m = $1) =~ s/[^\n]/ /g; $m }ge;
  my $n = 0; for (split /\n/, $_, -1) { $n++; print "$ARGV:$n\n" if /!!/ }'); [ -n "$b" ] && bad "not-null assertion (!!) in core:
$b"

# A test class with a production class's full name shadows it on the test classpath.
s=$(pick '^core/src/(main|test)/.*\.kt$' | each perl -ne '$p = $1 if /^package\s+([\w.]+)/; close ARGV if eof;
  print "$p.$1\n" if /^(?:(?:private|internal|public|data|sealed|abstract|open|enum|annotation|value|fun)\s+)*(?:class|object|interface)\s+(\w+)/' | sort | uniq -d); [ -n "$s" ] && bad "class declared in both core main and test: $s"

# Load each baseline once. Keep the entire path, including any spaces.
limits=$(sizes | gawk '
  { n = $1; sub(/^[0-9]+ /, "") }
  ARGIND == 1 { budget[$0] = n; next }
  $0 in budget { if (n > budget[$0]) print $0 " has " n " lines, budget " budget[$0]; next }
  n > 400 { print "new file " $0 " has " n " lines (limit 400)" }
' "$G/budget.txt" -) || bad "could not check file sizes"
[ -n "$limits" ] && bad "$limits"

# Pattern counts may fall but never rise.
growth=$(patterns | gawk '
  { name = $1; count = $2; sub(/^[^ ]+ [0-9]+ /, "") }
  ARGIND == 1 { baseline[name, $0] = count; next }
  count > baseline[name, $0] + 0 { print $0 ": " count " x " name " (baseline " (baseline[name, $0] + 0) ")" }
' "$G/patterns.txt" -) || bad "could not check patterns"
[ -n "$growth" ] && bad "$growth: use the theme, Material components and shared helpers (docs/WORKER-NOTES.md)"

# Protected paths in a worker's worktree. The base is where the branch left the main
# checkout's branch (GATE_BASE overrides it for the self-test); the list comes from the base.
if [ "$(git rev-parse --git-dir)" != "$(git rev-parse --git-common-dir)" ] && [ -z "${GATE_OWNED_OK:-}" ]; then
  base=${GATE_BASE:-$(git merge-base HEAD "$(git --git-dir="$(git rev-parse --git-common-dir)" rev-parse HEAD)")}
  owned=$( { git show "$base:$G/owned.txt" 2>/dev/null || cat $G/owned.txt; } | grep -v '^#' | grep . | paste -sd '|')
  o=$( { git diff --name-only "$base"; git ls-files -o --exclude-standard; } | grep -E "^($owned)$")
  [ -n "$o" ] && bad "Protected files changed in a worker worktree (report the change instead): $o"
fi

[ $fail = 0 ] && echo "gate: ok"
exit $fail
