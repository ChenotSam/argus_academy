#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
classpath=$(clojure -Spath)
clj-kondo --lint "$classpath" --dependencies --copy-configs --skip-lint
clj-kondo --lint src test shared frontend dev/argus build.clj
