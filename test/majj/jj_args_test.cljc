(ns majj.jj-args-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.jj-args :as jj-args]))

(deftest rebase-args-default-to-a-destination-and-fill-in-the-source
  (is (= [] (jj-args/rebase-args "x" "  ")))
  (is (= ["rebase" "-s" "x" "-d" "main | @"] (jj-args/rebase-args "x" " main | @ ")))
  (is (= ["rebase" "-r" "x" "-d" "root()"] (jj-args/rebase-args "x" "-r -d root()")))
  (is (= ["rebase" "-s" "x" "-A" "main"] (jj-args/rebase-args "x" "-A main")))
  (is (= ["rebase" "-r" "y" "-d" "a b"] (jj-args/rebase-args "x" "-r y -d \"a b\""))))

(deftest selection-args-copy-partially-selected-files-from-a-staged-dir
  (is (= ["--" "root-file:\"a \\\"b\\\"\""]
         (jj-args/selection-args {:partial-files {} :paths ["a \"b\""]} "/tmp/s")))
  (is (= ["--tool" "majj"
          "--config" "merge-tools.majj.program=\"cp\""
          "--config" "merge-tools.majj.edit-args=[\"-rf\",\"/tmp/s/.\",\"$right/\"]"
          "--" "root-file:\"a\""]
         (jj-args/selection-args {:partial-files {"a" "x\n"} :paths ["a"]} "/tmp/s"))))

(deftest bookmark-revset-matches-local-and-remote-bookmark-names
  (is (= "bookmarks(substring-i:\"rev\") | remote_bookmarks(substring-i:\"rev\")"
         (jj-args/bookmark-revset "rev")))
  (is (= "remote_bookmarks(substring-i:\"review-git\", substring-i:\"rev\")"
         (jj-args/bookmark-revset "review-git@rev")))
  (is (= "bookmarks(substring-i:\"a\\\"b\") | remote_bookmarks(substring-i:\"a\\\"b\")"
         (jj-args/bookmark-revset "a\"b"))))
