(ns majj.diff-test
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]
   [majj.ansi :as ansi]
   [majj.diff :as diff]
   [majj.util :as util]))

(def ^:private esc "\u001b")

(defn- bold [s] (str esc "[1m" s esc "[0m"))
(defn- fg [n s] (str esc "[38;5;" n "m" s esc "[39m"))
(defn- added [s] (fg 2 (str "+" esc "[4m" s esc "[24m")))

(defn- show-text
  ([text] (show-text text {}))
  ([text opts] (ansi/build (diff/append-show ansi/builder text opts))))

(defn- show [diff-text]
  (show-text (str "Commit ID: " (fg 4 "abc") "\n\n    Describe it\n\n" diff-text)))

(defn- parse [text]
  (diff/parse-files (util/lines text)))

(deftest files-are-listed-under-a-changes-section-without-gits-headers
  (is (= ["Commit ID: abc"
          ""
          "    Describe it"
          ""
          "Changes    1 file, 1 insertion(+), 0 deletions(-)"
          "modified   x | 1 +"
          "@@ -1,1 +1,2 @@"
          " a"
          "+b"]
         (:lines (show (str (bold "diff --git a/x b/x") "\n"
                            (bold "index 1..2 100644") "\n"
                            (bold "--- a/x") "\n"
                            (bold "+++ b/x") "\n"
                            (fg 6 "@@ -1,1 +1,2 @@") "\n"
                            " a\n"
                            (added "b") "\n"))))))

(deftest diff-lines-keep-jjs-colors-but-not-its-token-underlines
  (let [text (show (str (bold "diff --git a/x b/x") "\n"
                        (fg 6 "@@ -1,1 +1,2 @@") "\n"
                        (added "b") "\n"))
        line (util/index-of (:lines text) "+b")]
    (is (= [{:fg {:kind :ansi :index 2}} {:fg {:kind :ansi :index 2}}]
           (map :style (filter #(= line (:line %)) (:spans text)))))))

(deftest each-file-is-labeled-with-how-it-changed
  (let [text (show "diff --git a/bin b/bin
old mode 100644
new mode 100755
index 1..2
Binary files a/bin and b/bin differ
diff --git a/gone b/gone
deleted file mode 100644
index 1..0
--- a/gone
+++ /dev/null
@@ -1,1 +0,0 @@
-x
diff --git a/mv1 b/mv2
rename from mv1
rename to mv2
diff --git a/sp ace b/sp ace
new file mode 100644
index 0..1
--- /dev/null
+++ b/sp ace
@@ -0,0 +1,1 @@
+x
\\ No newline at end of file
")]
    (is (= ["Changes    4 files, 1 insertion(+), 1 deletion(-)"
            "modified   bin        | (binary)"
            "old mode 100644"
            "new mode 100755"
            "Binary files a/bin and b/bin differ"
            "deleted    gone       | 1 -"
            "@@ -1,1 +0,0 @@"
            "-x"
            "renamed    mv1 -> mv2 | 0"
            "new file   sp ace     | 1 +"
            "@@ -0,0 +1,1 @@"
            "+x"
            "\\ No newline at end of file"]
           (drop-while #(not (str/starts-with? % "Changes")) (:lines text))))))

(deftest paths-are-read-without-the-a-and-b-prefixes-when-jj-omits-them
  (is (some #{"modified   x | 2 +-"}
            (:lines (show "diff --git x x\n@@ -1,1 +1,1 @@\n-a\n+b\n")))))

(deftest a-description-that-quotes-a-diff-is-not-mistaken-for-one
  (is (= ["Commit ID: abc" "" "    Fix a parser" "    diff --git a/x b/x"]
         (:lines (show-text "Commit ID: abc\n\n    Fix a parser\n    diff --git a/x b/x\n")))))

(deftest an-empty-change-has-no-changes-section
  (is (= ["Commit ID: abc" "" "    Describe it"]
         (:lines (show-text "Commit ID: abc\n\n    Describe it\n")))))

(deftest long-bars-are-scaled-down-keeping-counts-aligned
  (let [plus #(str/join (repeat % "+x\n"))
        text (show (str "diff --git a/big b/big\n@@ -0,0 +1,80 @@\n" (plus 80)
                        "diff --git a/small b/small\n@@ -1,0 +1,2 @@\n" (plus 2)))]
    (is (= [(str "modified   big   | 80 " (str/join (repeat 40 "+")))
            "modified   small |  2 +"]
           (filter #(re-find #" \| " %) (:lines text))))))

(deftest collapsed-files-keep-their-summary-line-but-hide-their-diff-lines
  (let [text (show-text "Commit ID: abc

    Describe it

diff --git a/first b/first
@@ -1,1 +1,2 @@
 a
+b
diff --git a/second b/second
@@ -1,1 +1,2 @@
 c
+d
" {:collapsed-files #{"first"}})]
    (is (= ["Commit ID: abc"
            ""
            "    Describe it"
            ""
            "Changes    2 files, 2 insertions(+), 0 deletions(-)"
            "modified   first  | 1 +"
            "modified   second | 1 +"
            "@@ -1,1 +1,2 @@"
            " c"
            "+d"]
           (:lines text)))
    (is (= {:header-line 5 :key "first" :kind :file} (get-in text [:fold-spans 5])))
    (is (= {:header-line 6 :key "second" :kind :file} (get-in text [:fold-spans 6])))
    (is (= {:header-line 7 :key "second\n0" :kind :chunk} (get-in text [:fold-spans 7])))
    (is (= {:header-line 7 :key "second\n0" :kind :chunk} (get-in text [:fold-spans 9])))))

(deftest collapsed-chunks-keep-their-header-line-but-hide-their-body-lines
  (let [text (show-text "Commit ID: abc

    Describe it

diff --git a/x b/x
@@ -1,2 +1,3 @@
 a
+b
 c
@@ -10,2 +11,3 @@
 d
+e
 f
" {:collapsed-chunks #{"x\n0"}})]
    (is (= ["Commit ID: abc"
            ""
            "    Describe it"
            ""
            "Changes    1 file, 2 insertions(+), 0 deletions(-)"
            "modified   x | 2 ++"
            "@@ -1,2 +1,3 @@"
            "@@ -10,2 +11,3 @@"
            " d"
            "+e"
            " f"]
           (:lines text)))
    (is (= {:header-line 5 :key "x" :kind :file} (get-in text [:fold-spans 5])))
    (is (= {:header-line 6 :key "x\n0" :kind :chunk} (get-in text [:fold-spans 6])))
    (is (= {:header-line 7 :key "x\n1" :kind :chunk} (get-in text [:fold-spans 7])))
    (is (= {:header-line 7 :key "x\n1" :kind :chunk} (get-in text [:fold-spans 10])))))

(deftest symlinks-are-recognized-by-their-git-file-mode
  (is (= [["new-link" true] ["changed-link" true] ["file" false]]
         (map (juxt :path :symlink?)
              (parse "diff --git a/new-link b/new-link
new file mode 120000
index 0000000000..48980ad58d
--- /dev/null
+++ b/new-link
@@ -0,0 +1,1 @@
+/etc/hostname
\\ No newline at end of file
diff --git a/changed-link b/changed-link
index 1111111111..2222222222 120000
--- a/changed-link
+++ b/changed-link
@@ -1,1 +1,1 @@
-a
\\ No newline at end of file
+b
\\ No newline at end of file
diff --git a/file b/file
index 1111111111..2222222222 100644
--- a/file
+++ b/file
@@ -1,1 +1,1 @@
-a
+b
")))))

(deftest discard-lines-reverts-individual-changed-lines-and-selections-of-them
  (let [[file] (parse "diff --git a/x b/x
@@ -1,5 +1,5 @@
 line 1
-old A
+new A
 line 2
-old B
+new B
 line 3
")
        current "line 1\nnew A\nline 2\nnew B\nline 3\n"]
    ;; Discard only "+new A" (line index 2 in chunk 0).
    (is (= "line 1\nline 2\nnew B\nline 3\n"
           (diff/discard-lines current file {0 #{2}})))
    ;; Discard only "-old A" (line index 1 in chunk 0), restoring "old A"
    ;; before "new A".
    (is (= "line 1\nold A\nnew A\nline 2\nnew B\nline 3\n"
           (diff/discard-lines current file {0 #{1}})))
    ;; Discard a selection covering "-old A", "+new A", " line 2", and "-old B"
    ;; (indices 1, 2, 4).
    (is (= "line 1\nold A\nline 2\nold B\nnew B\nline 3\n"
           (diff/discard-lines current file {0 #{1 2 4}})))))

(deftest append-file-diff-renders-selection-markers
  (let [[file] (parse "diff --git a/x b/x
@@ -1,2 +1,3 @@
 a
-b
+b1
@@ -10,1 +11,2 @@
 c
+d
")
        all-by-chunk (diff/changed-lines-by-chunk file)
        selected {0 #{1}}]
    (is (= :none (diff/file-selection-state all-by-chunk {})))
    (is (= :some (diff/file-selection-state all-by-chunk selected)))
    (is (= :all (diff/file-selection-state all-by-chunk {0 #{1 2} 1 #{1}})))
    (is (= ["[◐] @@ -1,2 +1,3 @@"
            "     a"
            "[●] -b"
            "[ ] +b1"
            "[ ] @@ -10,1 +11,2 @@"
            "     c"
            "[ ] +d"]
           (:lines (ansi/build (diff/append-file-diff ansi/builder file 0
                                                      {:selected-in-file selected})))))))

(deftest new-line-number-maps-diff-lines-to-lines-of-the-new-file
  (let [[file] (parse "diff --git a/f b/f
--- a/f
+++ b/f
@@ -3,4 +3,4 @@
 three
-four
+FOUR
+four and a half
 five
@@ -20,2 +21,0 @@
-twenty
-twenty-one
")]
    ;; The chunk header goes to the chunk's first line.
    (is (= 3 (diff/new-line-number file 0)))
    ;; A removed line goes to where it was, which the next new line now has.
    (is (= [3 4 4 5 6] (map #(diff/new-line-number file 0 %) (range 5))))
    ;; With no new lines, a chunk is where they were removed from.
    (is (= 21 (diff/new-line-number file 1)))
    (is (= 21 (diff/new-line-number file 1 1)))))

(deftest follow-line-maps-old-lines-to-where-they-are-in-the-new-file
  (let [[file] (parse "diff --git a/f b/f
--- a/f
+++ b/f
@@ -2,0 +3 @@
+new
@@ -5,5 +6,3 @@
 five
-six
-seven
+SEVEN
 eight
-nine
@@ -20,2 +18,0 @@
-twenty
-twenty-one
")]
    ;; Lines before any chunk stay where they were.
    (is (= [1 2] (map #(diff/follow-line file %) [1 2])))
    ;; Lines after an inserted one move down past it.
    (is (= [4 5 6] (map #(diff/follow-line file %) [3 4 5])))
    ;; A changed or removed line goes to where it was, which the next new
    ;; line now has.
    (is (= [7 7 8 9] (map #(diff/follow-line file %) [6 7 8 9])))
    ;; Lines after removed ones move up.
    (is (= [9 18] (map #(diff/follow-line file %) [10 19])))
    ;; With no new lines, removed lines go to the line after them.
    (is (= [19 19 19] (map #(diff/follow-line file %) [20 21 22])))
    ;; Without a diff, the file hasn't changed.
    (is (= 4 (diff/follow-line nil 4)))))
