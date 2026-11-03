(ns majj.working-copy-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.working-copy :as working-copy]))

(deftest working-copy-files-maps-each-line-to-its-file
  (is (= [[1 {:deleted? false :path "src/a.ts" :restore-paths ["src/a.ts"]}]
          [2 {:deleted? false :path "sp ace.txt" :restore-paths ["sp ace.txt"]}]
          [3 {:deleted? true :path "gone" :restore-paths ["gone"]}]
          [4 {:deleted? false :path "src/new.txt" :restore-paths ["src/old.txt" "src/new.txt"]}]
          [5 {:deleted? false :path "src/top.txt" :restore-paths ["top.txt" "src/top.txt"]}]
          [6 {:deleted? false :path "b/c" :restore-paths ["b/c"]}]]
         (seq (working-copy/working-copy-files "Working copy changes:
M src/a.ts
A sp ace.txt
D gone
R src/{old.txt => new.txt}
R {top.txt => src/top.txt}
C {a => b}/c
Working copy  (@) : yoqxwvmw 61433bf3 (no description set)
Parent commit (@-): nyuonnkm e9ca4c97 M not/a/file")))))

(deftest a-clean-working-copy-has-no-files
  (is (empty? (working-copy/working-copy-files
                "The working copy has no changes.\nWorking copy  (@) : x"))))
