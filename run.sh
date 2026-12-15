#!/usr/bin/env bash
# Roundshot build/run script.
#   ./run.sh            compile and launch at the scenario list
#   ./run.sh --scenario <name> [--seed n] [--placeholder-graphics]
#   ./run.sh selftest   engine + AI test suites
#   ./run.sh validate   validate data files under data/
#   ./run.sh fuzz [gamesPerScenario] [baseSeed] [mode]
#   ./run.sh uifuzz [gamesPerScenario] [baseSeed]
#   ./run.sh ai-bench [--a normal|hard|greedy|random] [--b ...] [--seeds n]
#   ./run.sh editor [file.scenario]   scenario editor (blank, or that file)
# Layer rules: com.roundshot.core must not import ai/desktop/AWT/Swing;
# com.roundshot.ai must not import desktop/AWT/Swing.
set -euo pipefail
cd "$(dirname "$0")"

# Pick a JDK: JAVA_HOME, then the workspace JDK, then PATH.
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JAVAC="$JAVA_HOME/bin/javac"; JAVA="$JAVA_HOME/bin/java"
elif [ -x "$HOME/workspace/tools/jdk21/bin/javac" ]; then
  JAVAC="$HOME/workspace/tools/jdk21/bin/javac"; JAVA="$HOME/workspace/tools/jdk21/bin/java"
else
  JAVAC="javac"; JAVA="java"
fi

# Layer check: fail the build if core imports ai/desktop/AWT/Swing, or
# ai imports desktop/AWT/Swing.
if grep -rnE '^import (com\.roundshot\.(ai|desktop)|java\.awt|javax\.swing)' src/com/roundshot/core/ ; then
  echo "LAYER VIOLATION: com.roundshot.core must not import com.roundshot.ai, com.roundshot.desktop, java.awt or javax.swing" >&2
  exit 1
fi
if [ -d src/com/roundshot/ai ] && grep -rnE '^import (com\.roundshot\.desktop|java\.awt|javax\.swing)' src/com/roundshot/ai/ ; then
  echo "LAYER VIOLATION: com.roundshot.ai must not import com.roundshot.desktop, java.awt or javax.swing" >&2
  exit 1
fi

mkdir -p out
find src -name '*.java' > out/sources.txt
"$JAVAC" --release 17 -encoding UTF-8 -d out @out/sources.txt

case "${1:-}" in
  ""|--*)
    exec "$JAVA" -cp out com.roundshot.desktop.Main data "$@"
    ;;
  selftest)
    "$JAVA" -cp out com.roundshot.test.SelfTest data
    exec "$JAVA" -cp out com.roundshot.test.AiSelfTest data
    ;;
  editor)
    shift
    exec "$JAVA" -cp out com.roundshot.desktop.Main data --editor "$@"
    ;;
  ai-bench)
    shift
    exec "$JAVA" -cp out com.roundshot.ai.AiBench data "$@"
    ;;
  validate)
    exec "$JAVA" -cp out com.roundshot.data.ValidateMain data
    ;;
  fuzz)
    exec "$JAVA" -cp out com.roundshot.test.Fuzz data "${2:-500}" "${3:-1}" "${4:-enumerated}"
    ;;
  uifuzz)
    exec "$JAVA" -Djava.awt.headless=true -cp out com.roundshot.desktop.UiFuzz data "${2:-25}" "${3:-1}"
    ;;
  *)
    echo "Usage: ./run.sh [--cleanroom-graphics|--placeholder-graphics] [--scenario <name>] [--seed n] | [selftest|validate|fuzz|uifuzz|ai-bench|editor [file.scenario]]" >&2
    exit 2
    ;;
esac
