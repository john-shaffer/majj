(ns majj.jj
  "Runs jj. Each command returns a promise."
  (:require
   ["child_process" :as child-process]
   ["fs" :as fs]
   ["os" :as os]
   ["path" :as path]
   [clojure.string :as str]
   [majj.async :as async]
   [majj.config :as config]
   [majj.diff :as diff]
   [majj.error :as error]
   [majj.jj-args :as jj-args]
   [majj.status :as status]
   [majj.util :as util]
   [promesa.core :as p]))

(defn run-jj
  "Runs jj with `args` in `cwd`, resolving with its output, or rejecting with
  a majj.error/jj-error. With :color?, jj's output has color escapes. :env
  adds environment variables, and :global-args go before the subcommand."
  ([cwd args] (run-jj cwd args {}))
  ([cwd args {:keys [color? env global-args]}]
   (let [full-args (-> ["--no-pager" "--color" (if color? "always" "never")]
                       (into global-args)
                       (into args))
         options #js {:cwd cwd
                      :env (js/Object.assign #js {} js/process.env (clj->js env))
                      :maxBuffer (* 64 1024 1024)}]
     (p/create
       (fn [resolve reject]
         (child-process/execFile
           (:jj-path (config/get-config))
           (clj->js full-args)
           options
           (fn [err stdout stderr]
             (if err
               (reject (error/jj-error (or (not-empty (str/trim stderr)) (.-message err))))
               (resolve stdout)))))))))

(defn config-get [cwd name]
  (p/let [out (run-jj cwd ["config" "get" name])]
    (str/trim out)))

(defn entry-ids
  "The IDs (see majj.jj-args/entry-id) of the commits in `revset`."
  [cwd revset]
  (p/let [out (run-jj cwd ["log" "--no-graph" "--ignore-working-copy" "-r" revset
                           "-T" (str jj-args/entry-id " ++ \"\\n\"")])]
    (filterv seq (str/split-lines out))))

(defn find-root
  "The root of the jj workspace containing `dir`."
  [dir]
  (p/let [out (run-jj dir ["root"])]
    (str/trim out)))

(defn graph-revset
  "The revset of the status view's change graph when the majj.status.revset
  setting is empty, or nil for jj's default. See majj.status/graph-revset."
  [root recent-changes]
  (when (pos? recent-changes)
    (p/let [log-revset (config-get root "revsets.log")]
      (status/graph-revset log-revset recent-changes))))

(defn absorb
  "Moves changes in `revision` into the ancestors that last changed those
  lines (`jj absorb`)."
  [cwd revision & [opts]]
  (run-jj cwd ["absorb" "--from" revision] opts))

(defn abandon [cwd revisions & [opts]]
  (run-jj cwd (into ["abandon"] revisions) opts))

(defn bookmark-set
  "Points bookmark `name` at `revision`, creating or moving it."
  [cwd name revision]
  (run-jj cwd ["bookmark" "set" "--allow-backwards" "-r" revision "--" name]))

(defn with-selection
  "Calls `run` with the arguments that limit a jj command to `selection` (see
  majj.jj-args/selection-args), writing partially selected files' content to
  a temporary directory for the diff editor to copy. No selection means no
  arguments, so the command applies to everything."
  [selection run]
  (cond
    (nil? selection) (run [])
    (empty? (:partial-files selection)) (run (jj-args/selection-args selection nil))
    :else
    (p/let [staged-dir (.mkdtemp fs/promises (path/join (os/tmpdir) "majj-select-"))]
      (async/finally
        (p/do
          (p/doseq [[rel-path content] (:partial-files selection)]
            (let [target (path/join staged-dir rel-path)]
              (p/do
                (.mkdir fs/promises (path/dirname target) #js {:recursive true})
                (.writeFile fs/promises target content))))
          (run (jj-args/selection-args selection staged-dir)))
        #(.rm fs/promises staged-dir #js {:force true :recursive true})))))

(defn- run-with-selection [cwd base-args selection & [opts]]
  (with-selection selection #(run-jj cwd (into base-args %) opts)))

(defn commit
  "Commits the selected working copy changes (or all of them if none are
  selected) with the working copy's existing description."
  [cwd selection]
  (run-with-selection cwd ["commit" "--config" "ui.editor=\"true\""] selection))

(defn description [cwd revision]
  (run-jj cwd ["log" "--no-graph" "-r" revision "-T" "description"]))

(defn edit [cwd revision & [opts]]
  (run-jj cwd ["edit" revision] opts))

(defn new-change [cwd revision]
  (run-jj cwd ["new" revision]))

(defn next-change
  "Moves the working copy to the child of `@-` (`jj next`)."
  [cwd]
  (run-jj cwd ["next"]))

(defn prev-change
  "Moves the working copy to the parent of `@-` (`jj prev`)."
  [cwd]
  (run-jj cwd ["prev"]))

(defn rebase
  "Rebases `source` according to `input`. See majj.jj-args/rebase-args."
  [cwd source input & [opts]]
  (let [args (jj-args/rebase-args source input)]
    (when (seq args)
      (run-jj cwd args opts))))

(defn redo [cwd]
  (run-jj cwd ["redo"]))

(defn restore
  "Restores the given workspace-relative paths in the working copy from its
  parent(s)."
  [cwd paths]
  (run-jj cwd (into ["restore" "--"] (map jj-args/fileset) paths)))

(defn restore-changes
  "Restores the selected working copy changes from `@-`."
  [cwd selection & [opts]]
  (run-with-selection cwd ["restore"] selection opts))

(defn restore-revision
  "Restores all changes in `revision` as compared to its parents."
  [cwd revision & [opts]]
  (run-jj cwd ["restore" "-c" revision] opts))

(defn snapshot
  "Records the working copy's files in a jj operation."
  [cwd]
  (run-jj cwd ["util" "snapshot"]))

(defn split
  "Splits the selected working copy changes into a parent commit."
  [cwd selection]
  (run-with-selection cwd ["split" "-m" ""] selection))

(defn squash
  "Squashes the selected working copy changes (or all of them if none are
  selected) into `into`, or else `@-`."
  [cwd selection into & [opts]]
  (run-with-selection cwd
                      (cond-> ["squash" "--config" "ui.editor=\"true\""]
                        into (conj "--into" into))
                      selection
                      opts))

(defn undo [cwd]
  (run-jj cwd ["undo"]))

(defn working-copy-line
  "The line of `file` in the working copy that line `line` of it in `change`
  is now (see majj.diff/follow-line), or `line` if jj can't tell."
  [cwd change file line]
  (-> (p/let [out (run-jj cwd (jj-args/diff-to-working-copy-args change file))]
        (diff/follow-line (first (diff/parse-files (util/lines out))) line))
      (p/catch (constantly line))))

(defn repo-dir
  "The repo directory shared by all workspaces of the repository. In the
  main workspace `.jj/repo` is that directory; in secondary workspaces it is
  a file containing the path to it."
  [root]
  (let [jj-dir (path/join root ".jj")
        repo (path/join jj-dir "repo")]
    (if (.isFile (fs/statSync repo))
      (path/resolve jj-dir (str/trim (fs/readFileSync repo "utf8")))
      repo)))
