(ns majj.diff
  "Renders `jj show --git` like magit's revision buffer: git's per-file
  headers become one \"modified   path | 3 ++-\" line under a \"Changes\"
  section, and the hunks keep jj's colors.

  A file diff is a map of :label, :path, :from (for a rename or copy),
  :binary?, :symlink? (whether either side is a symlink, whose \"content\" is
  its target path), :insertions, :deletions, :headers (non-hunk lines after
  git's headers, e.g. mode changes or a binary notice, with their colors), and
  :chunks, each a map of :header (the `@@ ... @@` line) and :lines, with
  their colors.

  Rendering functions take and return an `majj.ansi` builder, recording what
  each line shows under its keys:
  - :fold-spans, line to the foldable section it's in: a map of :kind (:file
    or :chunk), :key, and :header-line.
  - :diff-lines, line to the diff line it shows: a map of :file, :chunk-index,
    :line-index (nil on the `@@ ... @@` chunk header line), and :changed?,
    whether it's an added (`+`) or removed (`-`) line.
  - :file-lines, line to the file diff whose summary line it is."
  (:require
   [clojure.string :as str]
   [majj.ansi :as ansi]
   [majj.util :as util]))

(def ^:private header-style {:bold true})
(def ^:private file-style {:fg {:kind :ansi :index 3}})
(def ^:private added-style {:fg {:kind :ansi :index 2}})
(def ^:private removed-style {:fg {:kind :ansi :index 1}})

;; The width of the labels, "new file   " and so on, as in magit.
(def ^:private label-width 11)
;; The most +'s and -'s in a file's bar. Longer bars are scaled down to fit.
(def ^:private max-bar 40)

;; jj indents the description, so a line starting with this begins the diff.
(def ^:private diff-git-re #"^diff --git ")
;; Extended header lines that the file's label or path stands in for.
(def ^:private hidden-re
  #"^(index |--- |\+\+\+ |(new|deleted) file mode |(rename|copy) (from|to) |(dis)?similarity index )")
;; Git's mode for symlinks, in "new file mode", "old mode", "index" and
;; similar header lines.
(def ^:private symlink-mode-re
  #"^(new file mode|deleted file mode|old mode|new mode|index \S+) 120000$")
(def ^:private hunk-header-re #"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")

(defn- display-path [{:keys [from path]}]
  (if from (str from " -> " path) path))

(defn- plural [n noun]
  (str n " " noun (when (not= 1 n) "s")))

(defn- round [x]
  #?(:clj (Math/round (double x))
     :cljs (js/Math.round x)))

(defn- bar-length
  "Scaled like git's stat: any change gets at least one character."
  [n scale]
  (if (pos? n) (max 1 (round (* n scale))) 0))

(defn- repeat-str [s n]
  (str/join (repeat n s)))

(defn changed-line?
  "Whether a chunk line is an added (`+`) or removed (`-`) line."
  [line]
  (let [plain (ansi/strip-ansi line)]
    (or (str/starts-with? plain "+") (str/starts-with? plain "-"))))

(defn selection-prefix [state]
  (case state
    :all "[●] "
    :some "[◐] "
    "[ ] "))

(defn changed-lines-by-chunk
  "The indices of added (`+`) and removed (`-`) lines in each chunk of `file`,
  as a sorted map of chunk index to a sorted set, without empty chunks."
  [file]
  (into (sorted-map)
        (keep-indexed (fn [i chunk]
                        (let [indices (into (sorted-set)
                                            (keep-indexed #(when (changed-line? %2) %1))
                                            (:lines chunk))]
                          (when (seq indices) [i indices]))))
        (:chunks file)))

(defn chunk-selection-state [all-in-chunk selected-in-chunk]
  (if (or (empty? all-in-chunk) (empty? selected-in-chunk))
    :none
    (let [n (count (filter #(contains? selected-in-chunk %) all-in-chunk))]
      (cond
        (zero? n) :none
        (= n (count all-in-chunk)) :all
        :else :some))))

(defn file-selection-state [all-by-chunk selected-by-chunk]
  (let [all (for [[c lines] all-by-chunk, j lines] [c j])
        total (count all)
        selected (count (filter (fn [[c j]] (contains? (get selected-by-chunk c) j)) all))]
    (cond
      (or (zero? total) (zero? selected)) :none
      (= selected total) :all
      :else :some)))

(defn- append-diff-line [b line]
  ;; jj underlines the changed tokens, which on a wholly added or removed line
  ;; is the whole line.
  (-> b
      (ansi/append-ansi line #(dissoc % :underline))
      ansi/newline*))

(defn- append-chunk
  [b file i chunk {:keys [by-chunk collapsed-chunks selected-in-file]}]
  (let [k (str (:path file) "\n" i)
        header-line (ansi/line b)
        selected-in-chunk (get selected-in-file i)
        b (cond-> (assoc-in b [:diff-lines header-line]
                            {:changed? false :chunk-index i :file file})
            selected-in-file (ansi/append (selection-prefix
                                            (chunk-selection-state (get by-chunk i)
                                                                   selected-in-chunk)))
            true (append-diff-line (:header chunk)))
        b (if (contains? collapsed-chunks k)
            b
            (reduce (fn [b [j line]]
                      (let [changed? (changed-line? line)]
                        (cond-> (assoc-in b [:diff-lines (ansi/line b)]
                                          {:changed? changed?
                                           :chunk-index i
                                           :file file
                                           :line-index j})
                          selected-in-file (ansi/append
                                             (if changed?
                                               (selection-prefix
                                                 (if (contains? selected-in-chunk j) :all :none))
                                               "    "))
                          true (append-diff-line line))))
                    b
                    (map-indexed vector (:lines chunk))))]
    (reduce #(assoc-in %1 [:fold-spans %2] {:header-line header-line :key k :kind :chunk})
            b
            (range header-line (ansi/line b)))))

(defn append-file-diff
  "Appends the headers and chunks of `file`, whose summary is on line
  `file-header-line`. With `selected-in-file`, a map of chunk index to the
  selected line indices in it, lines get selection markers."
  ([b file file-header-line]
   (append-file-diff b file file-header-line {}))
  ([b file file-header-line {:keys [collapsed-chunks selected-in-file]}]
   (let [opts {:by-chunk (when selected-in-file (changed-lines-by-chunk file))
               :collapsed-chunks collapsed-chunks
               :selected-in-file selected-in-file}
         b (reduce (fn [b line]
                     (cond-> (assoc-in b [:fold-spans (ansi/line b)]
                                       {:header-line file-header-line
                                        :key (:path file)
                                        :kind :file})
                       selected-in-file (ansi/append "    ")
                       true (append-diff-line line)))
                   b
                   (:headers file))]
     (reduce (fn [b [i chunk]] (append-chunk b file i chunk opts))
             b
             (map-indexed vector (:chunks file))))))

(defn- git-header-path
  "The path in `a/<path> b/<path>`, or `<path> <path>` when jj's
  diff.git.show-path-prefix is off. Renames and copies, the only diffs whose
  two paths differ, get theirs from the rename and copy lines instead."
  [paths]
  (let [n (count paths)
        halves? (odd? n)
        half (quot (dec n) 2)
        path (if halves? (subs paths 0 half) paths)
        second-start (min n (if halves? (inc half) (quot (inc n) 2)))]
    (if (and (str/starts-with? path "a/")
             (str/starts-with? (subs paths second-start) "b/"))
      (subs path 2)
      path)))

(defn- update-last [v f & args]
  (apply update v (dec (count v)) f args))

(defn- pop-empty [v]
  (if (= "" (peek v)) (pop v) v))

(defn- new-file [plain]
  {:binary? false
   :chunks []
   :deletions 0
   :headers []
   :insertions 0
   :label "modified"
   :path (git-header-path (subs plain (count "diff --git ")))
   :symlink? false})

(defn parse-files
  "The file diffs in the lines of `jj diff --git` output."
  [lines]
  (loop [[line & more :as lines] lines
         files []
         chunk? false
         from nil]
    (if (empty? lines)
      ;; The diff ends with a newline, which is not a line of the last file.
      (if (empty? files)
        files
        (update-last files (fn [file]
                             (if chunk?
                               (update file :chunks update-last update :lines pop-empty)
                               (update file :headers pop-empty)))))
      (let [plain (ansi/strip-ansi line)
            files (if (and (seq files) (not chunk?) (re-find symlink-mode-re plain))
                    (update-last files assoc :symlink? true)
                    files)]
        (cond
          (re-find diff-git-re plain)
          (recur more (conj files (new-file plain)) false nil)

          (empty? files)
          (recur more files chunk? from)

          (str/starts-with? plain "@@")
          (recur more (update-last files update :chunks conj {:header line :lines []}) true from)

          chunk?
          (recur more
                 (update-last files
                              (fn [file]
                                (cond-> (update file :chunks update-last update :lines conj line)
                                  (str/starts-with? plain "+") (update :insertions inc)
                                  (str/starts-with? plain "-") (update :deletions inc))))
                 chunk?
                 from)

          (str/starts-with? plain "new file mode ")
          (recur more (update-last files assoc :label "new file") chunk? from)

          (str/starts-with? plain "deleted file mode ")
          (recur more (update-last files assoc :label "deleted") chunk? from)

          (re-find #"^(rename|copy) from " plain)
          (recur more files chunk? (str/replace plain #"^\w+ from " ""))

          (re-find #"^(rename|copy) to " plain)
          (recur more
                 (update-last files assoc
                              :from from
                              :label (if (str/starts-with? plain "rename") "renamed" "copied")
                              :path (str/replace plain #"^\w+ to " ""))
                 chunk?
                 from)

          (not (re-find hidden-re plain))
          (recur more
                 (update-last files
                              (fn [file]
                                (-> file
                                    (update :binary? #(or % (str/starts-with? plain "Binary files ")))
                                    (update :headers conj line))))
                 chunk?
                 from)

          :else
          (recur more files chunk? from))))))

(defn- append-file-summary [b file {:keys [count-width path-width scale]}]
  (let [header-line (ansi/line b)
        {:keys [deletions insertions]} file
        total (+ insertions deletions)]
    (-> b
        (ansi/append (str (util/pad-end (:label file) label-width)
                          (util/pad-end (display-path file) path-width))
                     file-style)
        (ansi/append " | ")
        (as-> b (if (:binary? file)
                  (ansi/append b "(binary)")
                  (-> b
                      (ansi/append (util/pad-start total count-width))
                      (ansi/append (if (pos? total) " " ""))
                      (ansi/append (repeat-str "+" (bar-length insertions scale)) added-style)
                      (ansi/append (repeat-str "-" (bar-length deletions scale)) removed-style))))
        ansi/newline*
        (assoc-in [:fold-spans header-line] {:header-line header-line
                                             :key (:path file)
                                             :kind :file})
        (assoc-in [:file-lines header-line] file))))

(defn append-show
  "Appends `jj show --git` output, with files in `collapsed-files` (paths)
  and chunks in `collapsed-chunks` (\"<path>\\n<chunk index>\") collapsed."
  ([b ansi-text] (append-show b ansi-text {}))
  ([b ansi-text {:keys [collapsed-chunks collapsed-files]}]
   (let [lines (util/lines ansi-text)
         diff-start (let [i (util/find-index #(re-find diff-git-re (ansi/strip-ansi %)) lines)]
                      (if (neg? i) (count lines) i))
         b (ansi/append-ansi b (str/join "\n" (take diff-start lines)))
         files (parse-files (drop diff-start lines))]
     (if (empty? files)
       b
       (let [sum #(reduce + (map % files))
             totals (map #(+ (:insertions %) (:deletions %)) files)
             max-total (apply max totals)
             widths {:count-width (apply max (map (comp count str) totals))
                     :path-width (apply max (map (comp count display-path) files))
                     :scale (if (pos? max-total) (min 1 (/ max-bar (double max-total))) 1)}]
         (reduce (fn [b file]
                   (let [header-line (ansi/line b)
                         b (append-file-summary b file widths)]
                     (if (contains? collapsed-files (:path file))
                       b
                       (append-file-diff b file header-line
                                         {:collapsed-chunks collapsed-chunks}))))
                 (-> b
                     ansi/separate
                     (ansi/append (str/join ", "
                                            [(str (util/pad-end "Changes" label-width)
                                                  (plural (count files) "file"))
                                             (str (plural (sum :insertions) "insertion") "(+)")
                                             (str (plural (sum :deletions) "deletion") "(-)")])
                                  header-style)
                     ansi/newline*)
                 files))))))

(defn new-line-number
  "The 1-based line of the new file that line `line-index` of chunk
  `chunk-index` in `file` shows, or for the chunk's `@@` header, its first
  line. A removed line maps to where it was removed from."
  ([file chunk-index] (new-line-number file chunk-index 0))
  ([file chunk-index line-index]
   (let [chunk (get-in file [:chunks chunk-index])
         [_ _ _ start new-count] (when chunk
                                   (re-find hunk-header-re (ansi/strip-ansi (:header chunk))))]
     (cond
       (nil? start) 1
       ;; A chunk that only removes lines starts at the line before the
       ;; removal.
       (and new-count (zero? (util/parse-int new-count))) (max 1 (util/parse-int start))
       :else (+ (util/parse-int start)
                (count (filter #(let [plain (ansi/strip-ansi %)]
                                  (or (str/starts-with? plain " ")
                                      (str/starts-with? plain "+")))
                               (take (or line-index 0) (:lines chunk)))))))))

(defn- chunk-range
  "The first line and number of lines of one side of a chunk, from the start
  and count in its header. A side with no lines starts after the line its
  start names."
  [start n]
  (let [start (util/parse-int start)
        n (if n (util/parse-int n) 1)]
    [(if (zero? n) (inc start) start) n]))

(defn- follow-line-in-chunk
  "The line of the new file that `line` of the old file is, in `chunk`,
  whose sides start at lines `old` and `new`."
  [chunk line old new]
  (loop [[l & more] (:lines chunk)
         old old
         new new]
    (let [c (some-> l ansi/strip-ansi first)
          old-side? (contains? #{\space \-} c)]
      (if (or (nil? c) (and old-side? (= old line)))
        new
        (recur more
               (cond-> old old-side? inc)
               (cond-> new (contains? #{\space \+} c) inc))))))

(defn follow-line
  "The 1-based line of the new file of `file`, a file diff, that line `line`
  of its old file is now. A changed or removed line goes to where it was,
  which the next new line now has. With no diff, the line is unchanged."
  [file line]
  (loop [[chunk & more] (:chunks file)
         delta 0]
    (if-let [[_ old-start old-n new-start new-n]
             (some->> chunk :header ansi/strip-ansi (re-find hunk-header-re))]
      (let [[old-start old-n] (chunk-range old-start old-n)
            [new-start new-n] (chunk-range new-start new-n)]
        (cond
          (< line old-start) (+ line delta)
          (< line (+ old-start old-n)) (follow-line-in-chunk chunk line old-start new-start)
          :else (recur more (- (+ new-start new-n) (+ old-start old-n)))))
      (+ line delta))))

(defn- chunk-replacement
  "The lines of the new file that `chunk` stands for, with the changed lines
  in `selected` reverted."
  [chunk selected]
  (let [lines (:lines chunk)
        n (count lines)]
    (keep-indexed
      (fn [j line]
        (let [plain (ansi/strip-ansi line)
              keep? (case (first plain)
                      \space true
                      \+ (not (contains? selected j))
                      \- (contains? selected j)
                      false)]
          (when keep?
            (let [no-newline? (and (< (inc j) n)
                                   (str/starts-with? (ansi/strip-ansi (lines (inc j))) "\\"))]
              (str (subs plain 1) (when-not no-newline? "\n"))))))
      lines)))

(defn- splice [v start n items]
  (let [start (max 0 (min start (count v)))
        end (min (count v) (+ start n))]
    (into (subvec v 0 start) cat [items (subvec v end)])))

(defn discard-lines
  "`content` with the selected changed lines (`+` or `-`) in `file` reverted:
  discarded `+` lines are removed and discarded `-` lines are restored.
  `discarded` maps chunk indices to sets of line indices."
  [content file discarded]
  (->> (sort > (keys discarded))
       (reduce (fn [file-lines chunk-index]
                 (let [chunk (get-in file [:chunks chunk-index])
                       selected (get discarded chunk-index)
                       [_ _ _ start new-count] (when chunk
                                                 (re-find hunk-header-re
                                                          (ansi/strip-ansi (:header chunk))))]
                   (if (or (nil? start) (nil? selected))
                     file-lines
                     (let [start (util/parse-int start)
                           new-count (if new-count (util/parse-int new-count) 1)]
                       (splice file-lines
                               (if (zero? new-count) start (dec start))
                               new-count
                               (chunk-replacement chunk selected))))))
               (vec (re-seq #"[^\n]*\n|[^\n]+" content)))
       str/join))
