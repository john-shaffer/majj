(ns majj.ansi-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.ansi :as ansi]))

(def ^:private esc "\u001b")

(defn- styled [text]
  (ansi/build (ansi/append-ansi ansi/builder text)))

(deftest plain-text-has-no-spans
  (is (= {:lines ["hello" "world"] :spans []}
         (styled "hello\nworld\n"))))

(deftest colors-from-jj-log-output-become-spans
  ;; Shaped like `jj log --color always`: bold magenta shortest prefix, dim
  ;; rest, then a plain separator.
  (let [line (str "@  " esc "[1m" esc "[38;5;13mk" esc "[38;5;8mmsumtwq" esc "[39m "
                  esc "[38;5;3mjdsha@pm.me" esc "[39m" esc "[0m")
        text (styled (str line "\n│  " esc "[1m" esc "[38;5;10m(empty)" esc "[0m\n"))]
    (is (= ["@  kmsumtwq jdsha@pm.me" "│  (empty)"] (:lines text)))
    (is (= [{:line 0 :start 3 :end 4 :style {:bold true :fg {:kind :ansi :index 13}}}
            {:line 0 :start 4 :end 11 :style {:bold true :fg {:kind :ansi :index 8}}}
            {:line 0 :start 11 :end 12 :style {:bold true}}
            {:line 0 :start 12 :end 23 :style {:bold true :fg {:kind :ansi :index 3}}}
            {:line 1 :start 3 :end 10 :style {:bold true :fg {:kind :ansi :index 10}}}]
           (:spans text)))))

(deftest styles-carry-across-newlines
  (let [text (styled (str esc "[31mab\ncd" esc "[0m e"))]
    (is (= ["ab" "cd e"] (:lines text)))
    (is (= [[0 0 2] [1 0 2]]
           (map (juxt :line :start :end) (:spans text))))))

(deftest sgr-codes
  (is (= {:bold true :dim true :italic true :underline true}
         (ansi/apply-sgr {} "1;2;3;4")))
  (is (= {:italic true}
         (ansi/apply-sgr {:bold true :dim true :italic true} "22")))
  (is (= {} (ansi/apply-sgr {:bold true} "")))
  (is (= {:fg {:kind :ansi :index 12} :bg {:kind :ansi :index 1}}
         (ansi/apply-sgr {} "94;41")))
  (is (= {:fg {:kind :rgb :r 1 :g 2 :b 3}}
         (ansi/apply-sgr {} "38;2;1;2;3")))
  (is (= {:fg {:kind :rgb :r 255 :g 0 :b 0}}
         (ansi/apply-sgr {} "38:5:196")))
  (is (= {} (ansi/apply-sgr {:fg {:kind :ansi :index 1}} "39"))))

(deftest palette-256
  (is (= {:kind :ansi :index 4} (ansi/color-256 4)))
  (is (= {:kind :rgb :r 0 :g 0 :b 0} (ansi/color-256 16)))
  (is (= {:kind :rgb :r 255 :g 255 :b 255} (ansi/color-256 231)))
  (is (= {:kind :rgb :r 8 :g 8 :b 8} (ansi/color-256 232))))

(deftest non-color-escapes-are-dropped
  (let [link (str esc "]8;;https://example.com" esc "\\link" esc "]8;;" esc "\\")]
    (is (= "link" (ansi/strip-ansi (str esc "[2K" link esc "[?25h"))))
    (is (= [] (:spans (styled link))))))

(deftest separate-leaves-exactly-one-blank-line
  (is (= ["a" "" "b"]
         (-> ansi/builder
             (ansi/append "a\n\n\n")
             ansi/separate
             (ansi/append "b")
             ansi/build
             :lines))))
