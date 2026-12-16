# Argus Academy development

- Build browser features in ClojureScript under `frontend/argus/`. Put reusable rules in `shared/argus/` as `.cljc` files and test them on the JVM. Do not add handwritten JavaScript or edit the generated `resources/public/academy.js`.
- Reuse DOM helpers in `argus.ui` and god names, roles, and portrait positions in `argus.roster`. Keep the roster in sprite order. Register new pages in `argus.app` and reuse the existing navigation and stylesheet.
- Keep feature changes in their own worktree. Check for local edits before syncing with main and preserve other contributors' work.
- Run `clojure -M:cljs` to refresh the browser bundle and `clojure -M:test` for the test suite. Run `./scripts/lint.sh` for Clojure and ClojureScript linting. Exercise affected browser flows after frontend changes.
- For packaging changes, verify `clojure -T:build uber` includes the generated bundle. Keep generated output and local caches out of Git.
