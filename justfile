# List recipes
default:
    @just --list

# Build the extension into ./result
build: _snapshot
    nix build .#majj

# Build the CLI's native binary into ./result-cli
build-cli: _snapshot
    nix build .#cli -o result-cli

# Run every flake check, printing the test log of any that fail
check: _snapshot
    #!/usr/bin/env bash
    set -euo pipefail
    system=$(nix eval --impure --raw --expr builtins.currentSystem)
    for name in $(nix eval --raw ".#checks.$system" --apply 'c: toString (builtins.attrNames c)'); do
        just _check "$name"
    done

# Compile the extension into ./out, e.g. before launching it with F5
compile:
    nix develop -c npm run compile

# Measure the CLI scenarios' line coverage into ./result-coverage, and print it
coverage-cli: _snapshot
    nix build .#cli-coverage -o result-coverage
    @cat result-coverage/summary.txt
    @echo "Details: result-coverage/html/index.html"

# Format source files with sand, and Clojure files with standard-clj
format:
    sand format $(jj file list | grep -E '\.(json|nix)$|(^|/)justfile$' | grep -vE '(^|/)(deps-lock|package-lock)\.json$')
    standard-clj fix src test

# Run majj in the terminal on the JVM, which builds faster than build-cli
run *args: _snapshot
    #!/usr/bin/env bash
    set -euo pipefail
    "$(nix build --no-link --print-out-paths .#cli-jar)/bin/majj" {{ args }}

# Run the CLI's tact scenarios against its native binary
test-cli: (_check "cli-scenarios")

# Run the unit tests
test-unit: (_check "unit-tests")

# Update deps-lock.json after changing deps.edn
update-deps-lock:
    nix develop -c deps-lock

# Run the integration tests in VS Code
test-vscode: (_check "vscode-tests")

# Build a test report and fail with its log if the tests failed
_check name: _snapshot
    #!/usr/bin/env bash
    set -euo pipefail
    report=$(nix build --no-link --print-out-paths ".#{{ name }}-report")
    status=$(cat "$report/status")
    if [[ $status != 0 ]]; then
        cat "$report/log"
        echo "{{ name }} failed with exit status $status" >&2
        exit 1
    fi
    echo "{{ name }}: passed"

# Nix reads the git index, which jj only updates when it snapshots the working copy
_snapshot:
    @jj util snapshot
