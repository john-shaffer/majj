# majj

A [Magit](https://magit.vc/)-style interface for [Jujutsu (jj)](https://github.com/jj-vcs/jj) in VS Code,
in the spirit of [edamagit](https://github.com/kahole/edamagit).

Early days: for now there is a status view, a change view, and a help view,
in VS Code and in the terminal (see [Terminal](#terminal)).

## Status view

Run **Majj: Status** (`alt+x j`) to open `status.majj` for the jj workspace of the
active file (or the first workspace folder in a jj repo). Outside of any jj repo,
the view says so and how to create one. It shows `jj status`
followed by the change graph from `jj log`, with jj's own colors:

```
Working copy  (@) : kmsumtwq ffd642af (no description set)
Parent commit (@-): rlprsrnn 36f55765 master | Retry requests rejected for an expired signature

Working copy changes:
[ ] A c.txt

Changes:
@  kmsumtwq jdsha@pm.me 2026-10-14 12:29:28 ffd642af
│  (no description set)
○  rlprsrnn jdsha@pm.me 2026-10-14 11:01:18 master 36f55765
│  Retry requests rejected for an expired signature
```

Press `g` in the view to refresh it, `h` or `?` to open `help.majj`, `q` to close a
view, `ctrl+z` / `ctrl+y` to run `jj undo` / `jj redo`, `[` / `]` to run
`jj prev` / `jj next` (in `change.majj`, to show the parent or child change when
there's just one), `enter` (or a double-click) on a change in the graph to open
`change.majj` with its `jj show` output, `k` on a change or commit (or a
selection of them) to run `jj abandon` on it, `a` to run `jj absorb` from it (or from the working copy
elsewhere), `b` to set a bookmark on it (`jj bookmark set`), `d` to edit its
description (`jj describe`), `e` to run `jj edit` on it, `n` to start a new
change on it (`jj new`), or `r` to run `jj rebase` on it. Like magit's revision
buffer, `change.majj` and `help.majj` open as preview tabs, which the next one
you open replaces. Press `enter` (or double-click) on a
file under "Working copy changes" to open the file, or on a diff line to open
its file at that line (in `change.majj`, where that line is now, following the
changes made to the file since), `tab` on a file or diff chunk to
show or hide it (also in `change.majj`) or on `(elided revisions)` in the graph
to show those changes (and on one of them to hide them again), `space` on a
file, chunk, or changed line to toggle its selection (`[ ]` / `[◐]` / `[●]`),
`c` to commit the selected changes, or the whole working copy if none are
selected (`jj commit`), opening the description for editing if it has none, `s`
to split the selected changes (`jj split`), `S` to squash changes into the
change at point, or else `@-` (`jj squash`), `X` to restore changes
(`jj restore`), or `k` to discard a file, chunk, or changed lines, or the files
and lines in a selection, without asking (`ctrl+z` brings them back). In
`change.majj`, the keys that act on the change at point (`a`, `b`, `d`, `e`, `k`,
`n`, `r`, `S`, `X`, and their menus) act on the change it shows.

Press `-` and then a command's key to set its arguments in a menu before
running it. `- n` for `jj new` starts with the change at
point as the parent. In the menu, press `o` or `r` to pick parents, `m` to set
the message, `e` to toggle editing the new change (`--no-edit`), `A` or `B` to
pick changes to insert it after or before, `h` or `?` for `jj help new`, and `n`
to run it. Options that are rarely needed have no key: click or move to "Ignore
immutable changes" and press `enter` to toggle `--ignore-immutable`. The
commands that can rewrite immutable changes have menus with that option too:
`- a`, `- d`, `- e`, `- k`, `- r`, `- S` and `- X`, where the command's own key
runs it and `h` or `?` shows jj's help for it. Escape or `q` closes a menu. When picking changes, type to match
the changes in the graph by ID, bookmark, description, or author, type part of
a bookmark's name, or `name@remote` for a remote bookmark, to see the changes
with matching bookmarks, or type a revset to see the changes in it. Picking a change that's already picked (marked
with a check) removes it, and the first parent picked replaces the starting one.

When jj needs a description, majj opens jj's draft in an editor tab, with the
change's diff below a `JJ: ignore-rest` line, which jj ignores along with
everything after it. Press `ctrl+c ctrl+c` to save it and finish, or
`ctrl+c ctrl+k` to cancel. Closing the tab finishes with what was last saved,
and a description with nothing but `JJ:` lines cancels. jj runs majj's own
helper as its editor, so this doesn't depend on the `code` command.

majj opens these in an editor group other than the active one: the first group,
or the second if the first is active, splitting the editor if there's only one. An open status view is shown in the group it's already in.

## Keybindings

| Command                              | Default         | When                       |
| ------------------------------------ | --------------- | -------------------------- |
| `majj.abandon`                       |                 | in the status view         |
| `majj.absorb`                        | `a`             | in status and change views |
| `majj.absorbMenu`                    | `- a`           | in status and change views |
| `majj.bookmark`                      | `b`             | in status and change views |
| `majj.cancelEditing`                 | `ctrl+c ctrl+k` | in a description editor    |
| `majj.commit`                        | `c`             | in the status view         |
| `majj.describe`                      | `d`             | in status and change views |
| `majj.describeMenu`                  | `- d`           | in status and change views |
| `majj.discard`                       | `k`             | in status and change views |
| `majj.discardMenu`                   | `- k`           | in status and change views |
| `majj.edit`                          | `e`             | in status and change views |
| `majj.editMenu`                      | `- e`           | in status and change views |
| `majj.finishEditing`                 | `ctrl+c ctrl+c` | in a description editor    |
| `majj.help`                          | `h`, `?`        | in majj views              |
| `majj.new`                           | `n`             | in status and change views |
| `majj.newMenu`                       | `- n`           | in status and change views |
| `majj.next`                          | `]`             | in status and change views |
| `majj.prev`                          | `[`             | in status and change views |
| `majj.rebase`                        | `r`             | in status and change views |
| `majj.rebaseMenu`                    | `- r`           | in status and change views |
| `majj.redo`                          | `ctrl+y`        | in majj views              |
| `majj.refresh`                       | `g`             | in majj views              |
| `majj.restore`                       | `X`             | in status and change views |
| `majj.restoreMenu`                   | `- X`           | in status and change views |
| `majj.split`                         | `s`             | in the status view         |
| `majj.squash`                        | `S`             | in status and change views |
| `majj.squashMenu`                    | `- S`           | in status and change views |
| `majj.status`                        | `alt+x j`       | anywhere                   |
| `majj.toggleFold`                    | `tab`           | in status and change views |
| `majj.toggleSelect`                  | `space`         | in the status view         |
| `majj.undo`                          | `ctrl+z`        | in majj views              |
| `majj.visit`                         | `enter`         | in status and change views |
| `workbench.action.closeActiveEditor` | `q`             | in majj views              |

Change them in **Preferences: Open Keyboard Shortcuts** (search for "majj"), or in
`keybindings.json`:

```json
{ "key": "ctrl+c j", "command": "majj.status" },
{ "key": "alt+x j", "command": "-majj.status" }
```

## Settings

| Setting                         | Default | Description |
| ------------------------------- | ------- | ----------- |
| `majj.autoRefresh.mode`         | `watch` | `off`, `poll`, or `watch`. |
| `majj.autoRefresh.pollInterval` | `5`     | Seconds between refreshes in `poll` mode. |
| `majj.jjPath`                   | `jj`    | jj executable. Only settable in user (not workspace) settings, so a repo can't choose what majj runs. |
| `majj.status.limit`             | `50`    | Maximum changes in the graph (0 = no limit). |
| `majj.status.recentChanges`     | `10`    | Ancestors of `@` always shown in the graph when `status.revset` is empty. |
| `majj.status.revset`            | `""`    | Revset for the change graph; empty uses jj's `revsets.log`. |

jj has no way to subscribe to repository changes (its watchman integration only
speeds up snapshots), so `watch` mode watches jj's operation heads
(`.jj/repo/op_heads`), which change after every jj operation, plus the files in
the workspace. `poll` mode re-runs jj on a timer instead, which helps where file
watching is unreliable (e.g. network file systems). Both apply to the status and
change views. Either way, refreshes only run while a view is visible; a hidden
view catches up when it is shown again.

Note that refreshing runs `jj status` or `jj show`, which snapshot the working
copy, just as running jj in a terminal does.

## Terminal

`majj` (built with `just build-cli` or `nix build .#cli`, or run with `nix run`)
opens the same status view in the terminal, for the jj workspace of the current
directory. `majj status` prints it and exits instead.

Its keys are the extension's, except that `[` and `]` move to the previous or
next change, file, or chunk rather than running `jj prev` and `jj next`. Move up
and down with the arrow keys, `ctrl+p` and `ctrl+n`, or a page at a time with
`PgUp` and `PgDn`. `ctrl+s` asks for some text and moves to the next line
that contains it. Press `h` or `?` for the full list. In a menu, the arrow keys (or `ctrl+p` and
`ctrl+n`) move between its entries and `enter` chooses one. In the `- n` menu,
`o`, `A` and `B` ask for a revset instead of picking from the graph.

Descriptions and files open in the editor jj would use (`JJ_EDITOR`,
`ui.editor`, `VISUAL`, `EDITOR`, or nano), which gets the whole terminal until
it exits. `enter` on a diff line opens its file at that line if `ui.editor`
uses `$line`, as in `ui.editor = ["vim", "+$line"]`. As with the extension, the
description comes with the change's diff below a `JJ: ignore-rest` line, and a
commit message with nothing but `JJ:` lines cancels the commit.

The terminal UI isn't configurable yet: it uses the extension's default
settings.

## Development

majj is written in ClojureScript, compiled with [shadow-cljs](https://github.com/thheller/shadow-cljs).
Code that doesn't need VS Code or Node is in `.cljc` files, which the terminal UI
shares. It's Clojure (`.clj` files), compiled with GraalVM native-image.

Recipes are in the [justfile](justfile) (`just` lists them):

```sh
just build             # the extension, into ./result
just build-cli         # the terminal UI's native binary, into ./result-cli
just coverage-cli      # the CLI scenarios' line coverage, into ./result-coverage
just check             # every flake check: unit tests, CLI scenarios, and VS Code integration tests on Linux
just compile           # the extension, into ./out
just format            # format sources with sand and standard-clj
just run               # the terminal UI on the JVM, which builds faster
just test-cli          # the terminal UI's tact scenarios
just test-unit
just test-vscode
just update-deps-lock  # after changing deps.edn
```

The CLI scenarios in `test/cli` are [tact](https://github.com/john-shaffer/tact)
scenarios. Without a terminal, `majj` reads keys from stdin and prints the
screen at the end, so they drive it with [test/bin/keys](test/bin/keys), as in
`keys find 'M a.txt' tab k | majj`. `find` moves to a line by its text with
`ctrl+s`, so that a scenario doesn't depend on where things are on the screen.
[test/bin/in-terminal](test/bin/in-terminal) runs majj on a terminal of its
own, for what only happens in one.

The integration tests run a real VS Code under Xvfb inside the Nix sandbox.
For interactive development, `nix develop`, then press F5 in VS Code to compile the
extension and launch an Extension Development Host.

`just build` (or `nix build .#vscodeExtension`) produces the extension under
`result/share/vscode/extensions/jdsha.majj`, usable with `vscode-with-extensions`
or home-manager's `programs.vscode`.

## License

[MIT](LICENSE)
