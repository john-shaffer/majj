(ns majj.cli.working-copy
  "Reads and writes working copy files for commands on selected or
  discarded lines."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [majj.diff :as diff]
   [majj.status :as status])
  (:import
   (java.io File)
   (java.nio.file Files LinkOption)))

(defn- file-path
  "The working copy file at `rel-path`, to read or write its lines. Refuses a
  path that is or goes through a symlink, which could point outside the
  workspace."
  [root rel-path]
  (reduce (fn [current part]
            (let [f (io/file current part)]
              (if (Files/isSymbolicLink (.toPath f))
                (throw (ex-info (str rel-path " is a symlink or inside one") {}))
                f)))
          (io/file root)
          (str/split rel-path #"[\\/]")))

(defn- read-file [root rel-path]
  (let [^File f (file-path root rel-path)]
    (if (Files/exists (.toPath f) (make-array LinkOption 0))
      (slurp f)
      "")))

(defn diff-paths
  "Both paths of a renamed or copied file, or else its one path."
  [{:keys [from path]}]
  (if from [from path] [path]))

(defn selection
  "The selected working copy changes in `status` for a jj command (see
  majj.jj-args/selection-args), or nil if there are none. :keep commits to
  the selected lines, and :discard to discarding them."
  [root status selected mode]
  (let [items (status/selected-files selected status)]
    (when (seq items)
      {:partial-files (into {}
                            (for [{:keys [file-diff selected unselected wc-file]} items
                                  :let [to-discard (if (= :keep mode) unselected selected)]
                                  ;; A symlink's only "lines" are its target, so
                                  ;; it goes in whole.
                                  :when (and file-diff to-discard (not (:symlink? file-diff)))]
                              [(:path wc-file)
                               (diff/discard-lines (read-file root (:path wc-file)) file-diff to-discard)]))
       :paths (vec (mapcat (comp :restore-paths :wc-file) items))})))

(defn lines-selection
  "The selection that restores the changed lines in `by-file` (see
  majj.status/discarded-lines-in)."
  [root status by-file]
  {:partial-files (into {}
                        (for [[rel-path chunks] by-file
                              :let [file-diff (get-in status [:diffs rel-path])]
                              :when (not (:symlink? file-diff))]
                          [rel-path (diff/discard-lines (read-file root rel-path) file-diff chunks)]))
   :paths (vec (mapcat (fn [[rel-path _]]
                         (let [file-diff (get-in status [:diffs rel-path])]
                           (if (:symlink? file-diff) (diff-paths file-diff) [rel-path])))
                       by-file))})

(defn discard-lines!
  "Discards the changed lines in `by-file` from the working copy, calling
  `restore` with the paths of a symlink instead, whose only line is its
  target."
  [root status by-file restore]
  (doseq [[rel-path chunks] by-file
          :let [file-diff (get-in status [:diffs rel-path])]]
    (if (:symlink? file-diff)
      (restore (diff-paths file-diff))
      (let [content (diff/discard-lines (read-file root rel-path) file-diff chunks)
            f (file-path root rel-path)]
        (io/make-parents f)
        (spit f content)))))
