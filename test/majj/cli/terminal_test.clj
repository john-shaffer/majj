(ns majj.cli.terminal-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.cli.terminal :as terminal])
  (:import
   (java.io ByteArrayInputStream)))

(defn- keys-for [s]
  (let [t {:in (ByteArrayInputStream. (.getBytes ^String s "UTF-8"))}]
    (take-while some? (repeatedly #(terminal/read-key t)))))

(deftest bytes-are-read-as-key-names
  (is (= ["a" "S" "space" "enter" "tab" "ctrl+z" "backspace" "é" "-" "?"]
         (keys-for "aS \r\t\u001a\u007fé-?"))))

(deftest escape-sequences-are-read-as-one-key
  (is (= ["up" "down" "pagedown" "home" "alt+v" "alt+<" "escape"]
         (keys-for "\u001b[A\u001bOB\u001b[6~\u001b[H\u001bv\u001b<\u001b"))))
