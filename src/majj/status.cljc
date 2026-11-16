(ns majj.status
  "The status buffer's text and the state behind it, apart from fetching the
  jj output it shows.

  Its data is a map of jj's output: :status, :diff (of the working copy),
  :log, the :revset shown (or nil for jj's default), and :revealed-by, the
  expanded elision's change that each change in the graph is shown for, if
  any.

  Its view state is a map of :expanded-files (paths), :collapsed-chunks
  (\"<path>\\n<chunk index>\"), and :selected, a map of path to chunk index to
  the set of selected line indices. A file without changed lines, which can
  only be selected whole, has chunk -1 with line -1."
  (:require
   [clojure.string :as str]
   [majj.ansi :as ansi]
   [majj.diff :as diff]
   [majj.error :as error]
   [majj.jj-args :as jj-args]
   [majj.util :as util]
   [majj.working-copy :as working-copy]))

(def ^:private header-style {:bold true})
(def ^:private no-repo-re #"There is no jj repo in")

;; Each log entry starts with its change ID between \x1e and \x1f, so that
;; lines can be mapped to changes whatever the user's log template looks
;; like. A divergent change ID is ambiguous, so those entries use their commit
;; ID.
(def ^:private mark-re #"\u001e([^\u001f]*)\u001f")

(defn marked-template [template]
  (str "\"\\x1e\" ++ " jj-args/entry-id " ++ \"\\x1f\" ++ (" template ")"))

;; jj's line for an edge through changes the revset leaves out, under the node
;; it comes from.
(def ^:private elided-re #"^[^~]*~\s+\(elided revisions\)\s*$")

(def ^:private commit-line-re #"^(Working copy\s+\(|Parent commit\b)")
(def ^:private commit-ids-re
  #"^(?:Working copy\s+\(|Parent commit\b)[^:]*:\s+(\S+)\s+([0-9a-f]+)")

(defn graph-revset
  "jj's default log revset, plus the working copy's last `recent-changes`
  ancestors. Like magit's recent commits, they give the graph some context
  when everything is pushed and the default revset shows little else."
  [log-revset recent-changes]
  (str "(" log-revset ") | ancestors(@, " (inc recent-changes) ")"))

(defn elided-revset
  "A revset of `change`, its ancestors in `base`, and the changes between
  them, which the graph would otherwise elide. present() keeps a change
  abandoned since from breaking the whole revset."
  [base change]
  (str "((" base " & ::present(" change "))::present(" change "))"))

(defn selectable-by-chunk
  "The lines of `file-diff` that can be selected, by chunk."
  [file-diff]
  (let [by-chunk (diff/changed-lines-by-chunk file-diff)]
    (if (empty? by-chunk)
      (sorted-map -1 (sorted-set -1))
      by-chunk)))

(defn diffs-by-path [diff-text]
  (into {} (map (juxt :path identity)) (diff/parse-files (util/lines diff-text))))

(defn- append-commit-lines [b status-lines]
  (reduce (fn [b line]
            (let [plain (ansi/strip-ansi line)]
              (if-not (re-find commit-line-re plain)
                b
                (let [[_ change-id commit-id] (re-find commit-ids-re plain)]
                  (cond-> b
                    change-id (assoc-in [:changes (ansi/line b)]
                                        (if (re-matches #"[k-z]+" change-id) change-id commit-id))
                    true (ansi/append-ansi line)
                    true ansi/newline*)))))
          b
          status-lines))

(defn- append-status-lines
  [b status-lines raw-files diffs {:keys [collapsed-chunks expanded-files selected]}]
  (reduce (fn [b [i line]]
            (let [wc-file (raw-files i)
                  header-line (ansi/line b)]
              (cond
                (re-find commit-line-re (ansi/strip-ansi line)) b

                wc-file
                (let [path (:path wc-file)
                      file-diff (diffs path)
                      selected-in-file (get selected path {})]
                  (cond-> (-> b
                              (ansi/append (diff/selection-prefix
                                             (diff/file-selection-state
                                               (selectable-by-chunk file-diff)
                                               selected-in-file)))
                              (ansi/append-ansi line)
                              ansi/newline*
                              (assoc-in [:files header-line] wc-file)
                              (assoc-in [:fold-spans header-line]
                                        {:header-line header-line :key path :kind :file}))
                    (and (contains? expanded-files path) file-diff)
                    (diff/append-file-diff file-diff header-line
                                           {:collapsed-chunks collapsed-chunks
                                            :selected-in-file selected-in-file})))

                :else (-> b (ansi/append-ansi line) ansi/newline*))))
          b
          (map-indexed vector status-lines)))

(defn- append-log [b {:keys [log revealed-by]}]
  (:b (reduce
        (fn [{:keys [b change node-changes]} line]
          (let [[marked id] (re-find mark-re line)
                change (if marked id change)
                b (cond-> b
                    (seq change) (assoc-in [:changes (ansi/line b)] change)
                    (get revealed-by change) (assoc-in [:revealed (ansi/line b)]
                                                       (get revealed-by change)))
                plain (ansi/strip-ansi line)
                elided (and (not marked)
                            (re-find elided-re plain)
                            (get node-changes (str/index-of plain "~")))]
            {:b (cond-> b
                  elided (assoc-in [:elisions (ansi/line b)] elided)
                  true (ansi/append-ansi (if marked (str/replace-first line marked "") line))
                  true ansi/newline*)
             :change change
             ;; The change of the last node drawn in each column of the graph.
             ;; The node is the last character of the graph before the entry.
             :node-changes (if marked
                             (assoc node-changes
                                    (dec (count (str/trimr (ansi/strip-ansi
                                                             (subs line 0 (str/index-of line marked))))))
                                    id)
                             node-changes)}))
        {:b b :change nil :node-changes {}}
        (util/lines log))))

(def ^:private empty-maps
  {:changes (sorted-map)
   :diff-lines (sorted-map)
   :elisions (sorted-map)
   :files (sorted-map)
   :fold-spans (sorted-map)
   :revealed (sorted-map)})

(defn- status-from [b diffs]
  (let [built (ansi/build b)]
    (assoc (select-keys built (keys empty-maps))
           :diffs diffs
           :text (select-keys built [:lines :spans]))))

(defn format-status
  "The status for `data` in view state `state`: a map of :text, the styled
  text, and of what's on each line of it, by line index:
  - :changes, the change shown in the change graph or a commit line.
  - :diff-lines and :fold-spans, as in majj.diff, for working copy diffs.
  - :elisions, the change whose elided ancestors an `(elided revisions)` line
    stands for.
  - :files, the working copy file on a line of jj's status.
  - :revealed, for a change shown only because of an expanded elision, that
    elision's change.
  It also has :diffs, the working copy's file diffs by path."
  ([data] (format-status data {}))
  ([data state]
   (let [raw-files (working-copy/working-copy-files (ansi/strip-ansi (:status data)))
         diffs (diffs-by-path (:diff data))
         status-lines (util/lines (str/trimr (:status data)))]
     (-> (merge ansi/builder empty-maps)
         (append-commit-lines status-lines)
         ansi/separate
         (append-status-lines status-lines raw-files diffs state)
         ansi/separate
         (ansi/append "Changes:" header-style)
         (cond-> (seq (:revset data)) (ansi/append (str " " (:revset data))))
         ansi/newline*
         (append-log data)
         (status-from diffs)))))

(defn error-status
  "The status explaining error `e` from fetching the status of `root`."
  [root e]
  (status-from
    (if (and (error/jj-error? e) (re-find no-repo-re (ex-message e)))
      (-> (merge ansi/builder empty-maps)
          (ansi/append (str "No jj repository in " root) header-style)
          ansi/separate
          (ansi/append-ansi (:output (ex-data e)))
          ansi/separate
          (ansi/append "Create one with `jj git init`, then press g to refresh."))
      (error/append-error (merge ansi/builder empty-maps) e))
    {}))

(defn- deselect [selected [path chunk line]]
  (let [lines (disj (get-in selected [path chunk]) line)
        by-chunk (if (empty? lines)
                   (dissoc (get selected path) chunk)
                   (assoc (get selected path) chunk lines))]
    (if (empty? by-chunk)
      (dissoc selected path)
      (assoc selected path by-chunk))))

(defn- changed-targets [diff-lines lines]
  (for [l lines
        :let [{:keys [changed? chunk-index file line-index]} (diff-lines l)]
        :when (and changed? (some? line-index))]
    [(:path file) chunk-index line-index]))

(defn- select-targets
  "The [path chunk line] that toggling the selection of lines `start` to
  `end` applies to."
  [{:keys [diff-lines diffs files]} start end]
  (let [file-targets (fn [path]
                       (for [[c lines] (selectable-by-chunk (diffs path)), j lines]
                         [path c j]))]
    (if (= start end)
      (let [wc-file (files start)
            {:keys [chunk-index file line-index] :as dl} (diff-lines start)]
        (cond
          wc-file (file-targets (:path wc-file))
          (and dl (nil? line-index)) (for [j (get (selectable-by-chunk file) chunk-index)]
                                       [(:path file) chunk-index j])
          :else (changed-targets diff-lines [start])))
      (let [lines (range start (inc end))]
        (or (seq (changed-targets diff-lines lines))
            (mapcat #(some-> (files %) :path file-targets) lines))))))

(defn toggle-select
  "Toggles the selection of what's on lines `start` to `end` of `status`:
  everything there is selected, unless it all already was."
  [selected status start end]
  (let [targets (select-targets status start end)]
    (cond
      (empty? targets) selected
      (every? (fn [[path chunk line]] (contains? (get-in selected [path chunk]) line)) targets)
      (reduce deselect selected targets)
      :else
      (reduce (fn [selected [path chunk line]]
                (update-in selected [path chunk] (fnil conj (sorted-set)) line))
              selected
              targets))))

(defn selected-files
  "The working copy files with selected changes, each a map of :wc-file and,
  for a partially selected file (`[◐]`), :file-diff, :selected (the changed
  lines that were selected) and :unselected (those that weren't), by chunk."
  [selected {:keys [diffs files]}]
  (for [wc-file (vals files)
        :let [path (:path wc-file)
              file-diff (diffs path)
              all-by-chunk (selectable-by-chunk file-diff)
              selected-by-chunk (get selected path)
              state (diff/file-selection-state all-by-chunk selected-by-chunk)]
        :when (or (= :all state) (and (= :some state) file-diff))]
    (if (= :all state)
      {:wc-file wc-file}
      {:file-diff file-diff
       :selected selected-by-chunk
       :unselected (into (sorted-map)
                         (keep (fn [[c lines]]
                                 (let [unselected (into (sorted-set)
                                                        (remove #(contains? (get selected-by-chunk c) %))
                                                        lines)]
                                   (when (seq unselected) [c unselected]))))
                         all-by-chunk)
       :wc-file wc-file})))

(defn prune
  "View state `state` without files, chunks, or lines that `data` no longer
  has."
  [state data]
  (let [valid? (set (map :path (vals (working-copy/working-copy-files
                                       (ansi/strip-ansi (:status data))))))
        diffs (diffs-by-path (:diff data))
        prune-file (fn [path by-chunk]
                     (let [all (selectable-by-chunk (diffs path))]
                       (into {}
                             (keep (fn [[c lines]]
                                     (let [valid (into (sorted-set) (filter #(contains? (get all c) %)) lines)]
                                       (when (seq valid) [c valid]))))
                             by-chunk)))]
    (-> state
        (update :expanded-files #(set (filter valid? %)))
        (update :collapsed-chunks #(set (filter (fn [k] (valid? (first (str/split k #"\n")))) %)))
        (update :selected #(into {}
                                 (keep (fn [[path by-chunk]]
                                         (when (valid? path)
                                           (let [pruned (prune-file path by-chunk)]
                                             (when (seq pruned) [path pruned])))))
                                 %)))))

(defn- on-lines [status k start end]
  (map val (subseq (get status k) >= start <= end)))

(defn files-in
  "The working copy files (see majj.working-copy) on lines `start` to `end`
  of `status`."
  [status start end]
  (on-lines status :files start end))

(defn changes-in
  "The distinct changes on lines `start` to `end` of `status`."
  [status start end]
  (distinct (on-lines status :changes start end)))

(defn discarded-lines-in
  "The changed diff lines (`+` or `-`) on lines `start` to `end` of
  `status`, as a map of path to chunk index to line indices. A single cursor
  on a `@@ ... @@` chunk header takes all changed lines in that chunk."
  [{:keys [diff-lines]} start end]
  (let [add (fn [m {:keys [chunk-index file]} j]
              (update-in m [(:path file) chunk-index] (fnil conj (sorted-set)) j))
        {:keys [chunk-index file line-index] :as dl} (when (= start end) (diff-lines start))]
    (if (and dl (nil? line-index))
      (reduce (fn [m [j line]] (if (diff/changed-line? line) (add m dl j) m))
              {}
              (map-indexed vector (get-in file [:chunks chunk-index :lines])))
      (reduce (fn [m l]
                (let [{:keys [changed? line-index] :as dl} (diff-lines l)]
                  (if (and changed? (some? line-index)) (add m dl line-index) m)))
              {}
              (range start (inc end))))))
