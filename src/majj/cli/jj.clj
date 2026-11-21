(ns majj.cli.jj
  "Runs jj for the CLI, waiting for it to finish."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [majj.diff :as diff]
   [majj.error :as error]
   [majj.jj-args :as jj-args]
   [majj.status :as status]
   [majj.util :as util])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

(def ^:dynamic *global-args*
  "Arguments for jj before the subcommand, such as `--ignore-immutable`."
  [])

(defn run-jj
  "Runs jj with `args` in `cwd`, returning its output, or throwing a
  majj.error/jj-error. With :color?, jj's output has color escapes. :env adds
  environment variables."
  ([cwd args] (run-jj cwd args {}))
  ([cwd args {:keys [color? env]}]
   (let [command (-> ["jj" "--no-pager" "--color" (if color? "always" "never")]
                     (into *global-args*)
                     (into args))
         pb (doto (ProcessBuilder. ^java.util.List command)
              (.directory (io/file cwd)))
         _ (.putAll (.environment pb) (or env {}))
         process (.start pb)
         _ (.close (.getOutputStream process))
         ;; Read stderr alongside stdout so that neither pipe fills up.
         err (future (slurp (.getErrorStream process)))
         out (slurp (.getInputStream process))
         exit (.waitFor process)]
     (if (zero? exit)
       out
       (throw (error/jj-error (or (not-empty (str/trim @err))
                                  (str "jj exited with status " exit))))))))

(defn config-get [cwd name]
  (str/trim (run-jj cwd ["config" "get" name])))

(defn entry-ids
  "The IDs (see majj.jj-args/entry-id) of the commits in `revset`."
  [cwd revset]
  (filterv seq (str/split-lines
                 (run-jj cwd ["log" "--no-graph" "--ignore-working-copy" "-r" revset
                              "-T" (str jj-args/entry-id " ++ \"\\n\"")]))))

(defn find-root
  "The root of the jj workspace containing `dir`."
  [dir]
  (str/trim (run-jj dir ["root"])))

(defn graph-revset
  "See majj.status/graph-revset."
  [root recent-changes]
  (status/graph-revset (config-get root "revsets.log") recent-changes))

(defn working-copy-line
  "The line of `file` in the working copy that line `line` of it in `change`
  is now (see majj.diff/follow-line), or `line` if jj can't tell."
  [cwd change file line]
  (try
    (let [out (run-jj cwd (jj-args/diff-to-working-copy-args change file))]
      (diff/follow-line (first (diff/parse-files (util/lines out))) line))
    (catch Exception _ line)))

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
    (let [staged-dir (.toFile (Files/createTempDirectory "majj-select-" (make-array FileAttribute 0)))]
      (try
        (doseq [[rel-path content] (:partial-files selection)
                :let [target (io/file staged-dir rel-path)]]
          (io/make-parents target)
          (spit target content))
        (run (jj-args/selection-args selection (str staged-dir)))
        (finally
          (doseq [f (reverse (file-seq staged-dir))]
            (io/delete-file f true)))))))
