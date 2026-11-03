(ns majj.cli.jj
  "Runs jj for the CLI, waiting for it to finish."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [majj.error :as error]
   [majj.jj-args :as jj-args]
   [majj.status :as status]))

(defn run-jj
  "Runs jj with `args` in `cwd`, returning its output, or throwing a
  majj.error/jj-error. With :color?, jj's output has color escapes. :env adds
  environment variables."
  ([cwd args] (run-jj cwd args {}))
  ([cwd args {:keys [color? env]}]
   (let [pb (doto (ProcessBuilder. ^java.util.List
                                   (into ["jj" "--no-pager" "--color" (if color? "always" "never")]
                                         args))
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
