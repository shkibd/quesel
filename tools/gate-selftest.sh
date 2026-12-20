#!/usr/bin/env bash
# Self-test for tools/gate.sh: each case plants one violation in a throwaway worktree and checks
# that the gate fails with the expected message (or passes, for the allowed cases). It tests the
# gate and baselines of the working tree, committed on top of HEAD inside the worktree, so an
# uncommitted gate change can be tested before it is committed. Takes about half a minute.
set -uo pipefail
cd "$(dirname "$0")/.."
repo=$PWD; wt=$(mktemp -d); fails=0; n=0
cleanup() { cd "$repo" && git worktree remove --force "$wt" >/dev/null 2>&1; rm -rf "$wt"; }
trap cleanup EXIT
git worktree add -q --detach "$wt" HEAD || exit 2
cp tools/gate.sh tools/gate-selftest.sh "$wt/tools/" && cp -r tools/gate/. "$wt/tools/gate/"
cd "$wt" || exit 2
git add -A tools && git -c user.name=gate -c user.email=gate@invalid commit -qm selftest --allow-empty
base=$(git rev-parse HEAD)
A=app/src/main/kotlin/org/quesel C=core/src/main/kotlin/org/quesel/core

# case NAME EXPECT(ok|message regex) [ENV=VALUE...] -- shell commands that plant the violation
case_() {
  local name=$1 want=$2; shift 2; local envs=()
  while [ "$1" != "--" ]; do envs+=("$1"); shift; done; shift
  git reset -q --hard "$base"; git clean -fdq
  bash -c "$*" || { echo "SETUP FAILED: $name"; fails=$((fails + 1)); return; }
  out=$(env GATE_BASE="$base" "${envs[@]}" tools/gate.sh 2>&1); rc=$?; n=$((n + 1))
  if [ "$want" = ok ]; then [ $rc = 0 ] && return
  elif [ $rc != 0 ] && grep -qE "$want" <<<"$out"; then return; fi
  echo "FAIL: $name (rc=$rc, wanted: $want)"; sed 's/^/    /' <<<"$out" | head -5; fails=$((fails + 1))
}

case_ clean ok --  true
case_ network-untracked 'network outside Net\.kt' -- "printf 'val s = java.net.Socket()\n' > $A/Zz.kt"
case_ js-interface 'Java exposed' -- "printf 'fun f(w: Any) = w.addJavascriptInterface()\n' > $A/Zz.kt"
case_ log-release 'logging outside debug' -- "printf 'fun f() { Log.d(\"t\", \"m\") }\n' > $A/Zz.kt"
case_ log-debug ok -- "printf 'fun f() {\n  if (BuildConfig.DEBUG)\n    Log.d(\"t\", \"m\")\n}\n' > $A/Zz.kt"
case_ core-bang 'not-null assertion' -- "printf 'fun f(a: Int?) = a!!\n' > $C/Zz.kt"
case_ core-bang-test 'not-null assertion' -- "printf 'fun f(a: Int?) = a!!\n' > core/src/test/kotlin/Zz.kt"
case_ core-bang-in-text ok -- "printf 'val s = \"no !!\" // !!\n/* !! */ val c = \"\\\\\"!!\"\nval t = \"\"\"\n!!\n\"\"\"\n' > $C/Zz.kt"
case_ shadow-class 'both core main and test' -- "printf 'package org.quesel.core.ocr\nprivate object DetPost\n' > core/src/test/kotlin/Zz.kt"
case_ new-file-size 'new file .*limit 400' -- "seq 401 | sed 's/^/\\/\\/ /' > $A/Zz.kt"
case_ spaced-size 'new file .*Zz extra.kt.*limit 400' -- "seq 401 | sed 's/^/\/\/ /' > '$A/Zz extra.kt'"
case_ budget 'budget' -- "seq 500 | sed 's/^/\\/\\/ /' >> $A/net/Engines.kt"
case_ ratchet-layout 'xml-text-size' -- "printf '<TextView android:textSize=\"12sp\"/>\n' > app/src/main/res/layout/zz.xml"
case_ ratchet-kotlin 'not-null-assert' -- "printf 'fun f(a: Int?) = a!!\n' > $A/Zz.kt"
case_ dependency 'new dependency' -- "mkdir zz && printf 'dependencies {\n    implementation(\"x:y:1\")\n}\n' > zz/build.gradle.kts"
case_ permission 'new permission' GATE_OWNED_OK=1 -- "sed -i 's#<application#<uses-permission android:name=\"android.permission.CAMERA\" />\n<application#' app/src/main/AndroidManifest.xml"
case_ exported 'new or changed exported' GATE_OWNED_OK=1 -- "sed -i 's#<application>#<application><service android:name=\"x\" android:exported=\"true\" />#' app/src/bench/AndroidManifest.xml"
case_ exported-swap 'new or changed exported' GATE_OWNED_OK=1 -- "sed -i 's#android:name=\".capture.Tile3\"#android:name=\".capture.Tile4\"#' app/src/main/AndroidManifest.xml"
case_ exported-unprotected 'new or changed exported' GATE_OWNED_OK=1 -- "sed -i 's#android.permission.BIND_QUICK_SETTINGS_TILE#x#' app/src/main/AndroidManifest.xml"
case_ owned-key-file 'Protected' -- "echo '// x' >> $A/ApiKeys.kt"
case_ owned-allowed ok GATE_OWNED_OK=1 -- "echo '// x' >> $A/ApiKeys.kt"
case_ owned-list-shortened 'Protected.*ApiKeys' -- "sed -i '/ApiKeys/d' tools/gate/owned.txt && echo '// x' >> $A/ApiKeys.kt"
case_ owned-untracked 'Protected' -- "printf 'x\n' > tools/gate/zz.txt"

echo "gate self-test: $((n - fails))/$n passed"
[ $fails = 0 ]
