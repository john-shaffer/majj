(ns majj.status-test
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]
   [majj.status :as status]))

(def ^:private data
  {:diff "diff --git a/b.txt b/b.txt
@@ -1,1 +1,3 @@
-b
+b1
+b2
"
   :log (str "@  \u001ewwwwwwww\u001fwwwwwwww me\n"
             "│  (no description set)\n"
             "○  \u001ekkkkkkkk\u001fkkkkkkkk me\n"
             "│  Second change\n"
             "~  (elided revisions)\n"
             "◆  \u001ezzzzzzzz\u001fzzzzzzzz root()\n")
   :revealed-by {}
   :revset ""
   :status "Working copy changes:
M b.txt
Working copy  (@) : wwwwwwww 0123abcd (no description set)
Parent commit (@-): kkkkkkkk 4567abcd Second change
"})

(deftest the-status-shows-commits-then-working-copy-changes-then-the-graph
  (let [{:keys [changes elisions files text]} (status/format-status data)]
    (is (= ["Working copy  (@) : wwwwwwww 0123abcd (no description set)"
            "Parent commit (@-): kkkkkkkk 4567abcd Second change"
            ""
            "Working copy changes:"
            "[ ] M b.txt"
            ""
            "Changes:"
            "@  wwwwwwww me"
            "│  (no description set)"
            "○  kkkkkkkk me"
            "│  Second change"
            "~  (elided revisions)"
            "◆  zzzzzzzz root()"]
           (:lines text)))
    (is (= {0 "wwwwwwww" 1 "kkkkkkkk" 7 "wwwwwwww" 8 "wwwwwwww" 9 "kkkkkkkk"
            10 "kkkkkkkk" 11 "kkkkkkkk" 12 "zzzzzzzz"}
           (select-keys changes (range (count (:lines text))))))
    (is (= {11 "kkkkkkkk"} elisions))
    (is (= [4] (keys files)))))

(defn- lines-of [state]
  (:lines (:text (status/format-status data state))))

(deftest selecting-lines-marks-them-and-their-file-and-chunk
  (let [state {:expanded-files #{"b.txt"}}
        formatted (status/format-status data state)
        line-of #(.indexOf (:lines (:text formatted)) %)
        selected (status/toggle-select {} formatted (line-of "[ ] +b2") (line-of "[ ] +b2"))]
    (is (= {"b.txt" {0 #{2}}} selected))
    (is (str/includes? (str/join "\n" (lines-of (assoc state :selected selected)))
                       "[◐] M b.txt\n[◐] @@ -1,1 +1,3 @@\n[ ] -b\n[ ] +b1\n[●] +b2"))
    (is (= [{:file-diff ((:diffs formatted) "b.txt")
             :selected {0 #{2}}
             :unselected {0 #{0 1}}
             :wc-file {:deleted? false :path "b.txt" :restore-paths ["b.txt"]}}]
           (status/selected-files selected formatted)))
    ;; Toggling the file selects all of it, and again, none of it.
    (let [file-line (line-of "[ ] M b.txt")
          all (status/toggle-select selected formatted file-line file-line)]
      (is (= {"b.txt" {0 #{0 1 2}}} all))
      (is (= {} (status/toggle-select all formatted file-line file-line))))))

(deftest pruning-drops-files-and-lines-that-are-gone
  (is (= {:collapsed-chunks #{"b.txt\n0"}
          :expanded-files #{"b.txt"}
          :selected {"b.txt" {0 #{1}}}}
         (status/prune {:collapsed-chunks #{"b.txt\n0" "gone\n0"}
                        :expanded-files #{"b.txt" "gone"}
                        :selected {"b.txt" {0 #{1 7}} "gone" {0 #{0}}}}
                       data))))
