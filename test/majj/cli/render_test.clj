(ns majj.cli.render-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.cli.render :as render]))

(deftest a-line-gets-escapes-for-its-spans
  (is (= "\u001b[0mab\u001b[0;1;31mcd\u001b[0me\u001b[0m"
         (render/styled-line "abcde" [{:end 4 :start 2 :style {:bold true :fg {:kind :ansi :index 1}}}] 80 {}))))

(deftest a-line-is-cut-to-the-width-and-highlighted-throughout
  (is (= "\u001b[0;7ma\u001b[0;7;38;2;1;2;3mb\u001b[0;7m"
         (render/styled-line "abcd" [{:end 3 :start 1 :style {:fg {:b 3 :g 2 :kind :rgb :r 1}}}] 2 {:reverse true}))))
