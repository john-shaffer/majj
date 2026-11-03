(ns majj.integration.run-tests
  "Launches VS Code with the extension under development on a scratch jj
  repo and runs the suite inside its extension host.

  MAJJ_TEST_VSCODE can point to a VS Code Electron binary (not the `code` CLI
  launcher, which detaches), as the flake's vscode-tests check does;
  otherwise @vscode/test-electron downloads VS Code."
  (:require
   ["@vscode/test-electron" :as test-electron]
   ["child_process" :as child-process]
   ["fs" :as fs]
   ["os" :as os]
   ["path" :as path]
   [promesa.core :as p]))

(defn- make-fixture-repo [dir env]
  (let [jj (fn [& args]
             (child-process/execFileSync "jj" (clj->js args) #js {:cwd dir :env env :stdio "pipe"}))]
    (fs/mkdirSync dir #js {:recursive true})
    (jj "git" "init")
    (fs/writeFileSync (path/join dir "a.txt") "a\n")
    (jj "commit" "-m" "First change")
    (jj "bookmark" "create" "feature" "-r" "@-")
    (fs/writeFileSync (path/join dir "b.txt") "b\n")
    (jj "commit" "-m" "Second change")
    (jj "new" "--no-edit" "root()" "-m" "Sibling change")
    (jj "new" "--no-edit" "@" "-m" "Descendant change")
    (fs/writeFileSync (path/join dir "c.txt") "c\n")))

(defn main [& _]
  (let [tmp (fs/mkdtempSync (path/join (os/tmpdir) "majj-test-"))
        repo (path/join tmp "repo")
        ;; Keep the user's jj config (templates, colors, revsets) out of the
        ;; test.
        jj-config (path/join tmp "jj-config.toml")
        _ (fs/writeFileSync jj-config "[user]\nname = \"Majj Test\"\nemail = \"majj-test@example.com\"\n")
        env (js/Object.assign #js {} js/process.env #js {:JJ_CONFIG jj-config})]
    (make-fixture-repo repo env)
    (-> (test-electron/runTests
          #js {:extensionDevelopmentPath (path/resolve js/__dirname "../../..")
               :extensionTestsEnv #js {:JJ_CONFIG jj-config :MAJJ_TEST_REPO repo}
               :extensionTestsPath (path/resolve js/__dirname "suite.js")
               :launchArgs #js [repo
                                "--disable-extensions"
                                "--disable-workspace-trust"
                                "--skip-welcome"
                                "--skip-release-notes"
                                "--user-data-dir" (path/join tmp "user-data")
                                "--extensions-dir" (path/join tmp "extensions")]
               :vscodeExecutablePath (or (not-empty (.. js/process -env -MAJJ_TEST_VSCODE))
                                         js/undefined)})
        (p/catch (fn [e]
                   (js/console.error "VS Code tests failed:" e)
                   (set! (.-exitCode js/process) 1)))
        (p/finally (fn [_ _] (fs/rmSync tmp #js {:force true :recursive true}))))))
