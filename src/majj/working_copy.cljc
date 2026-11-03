(ns majj.working-copy
  "Finds the files in `jj status`'s \"Working copy changes\" section, so that
  commands on one of its lines can open or restore the file."
  (:require
   [clojure.string :as str]
   [majj.util :as util]))

(def ^:private section "Working copy changes:")
(def ^:private file-re #"^([ACDMR]) (.*)$")
;; jj abbreviates a rename or copy as `prefix{from => to}suffix`.
(def ^:private rename-re #"\{([^{}]*) => ([^{}]*)\}")

(defn working-copy-files
  "The working copy file on each line of the \"Working copy changes\" section,
  as a sorted map of line index to a map of :path, :deleted?, and
  :restore-paths, the paths to pass to `jj restore` to undo the change."
  [status]
  (let [lines (util/lines status)
        start (util/index-of lines section)]
    (if (neg? start)
      (sorted-map)
      (->> (map-indexed vector lines)
           (drop (inc start))
           (map (fn [[i line]] [i (re-matches file-re line)]))
           (take-while second)
           (into (sorted-map)
                 (map (fn [[i [_ status-char raw-path]]]
                        (let [path (str/replace raw-path rename-re "$2")]
                          [i {:deleted? (= "D" status-char)
                              :path path
                              :restore-paths (if (= "R" status-char)
                                               [(str/replace raw-path rename-re "$1") path]
                                               [path])}]))))))))
