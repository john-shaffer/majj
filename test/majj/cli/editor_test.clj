(ns majj.cli.editor-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.cli.editor :as editor]))

(deftest a-command-string-is-split-at-each-space-like-jj-does
  (is (= ["emacs" "-nw"] (editor/split-command "emacs -nw")))
  (is (= ["vim" "" "-n"] (editor/split-command "vim  -n"))))

(deftest a-command-string-with-quotes-is-split-by-shell-rules
  (is (= ["/opt/my editor/bin/ed" "--wait" "a b"]
         (editor/split-command "'/opt/my editor/bin/ed' --wait \"a b\"")))
  (is (= ["say" "\"hi\""] (editor/split-command "say \"\\\"hi\\\"\"")))
  (is (= ["'unclosed" "quote"] (editor/split-command "'unclosed quote"))))

(deftest the-editor-comes-from-each-form-of-ui-editor
  (is (= {:args ["vim"] :env {}} (editor/parse-editor [["ui.editor" "\"vim\""]])))
  (is (= {:args ["code" "-w"] :env {}} (editor/parse-editor [["ui.editor" "[\"code\",\"-w\"]"]])))
  (is (= {:args ["vi" "-x"] :env {"A" "1"}}
         (editor/parse-editor [["ui.editor.env.A" "\"1\""] ["ui.editor.command" "[\"vi\",\"-x\"]"]]))))

(deftest the-path-goes-last-unless-an-argument-uses-it
  (is (= ["vim" "/f"] (editor/command {:args ["vim"]} "/f" 3)))
  (is (= ["hx" "/f:3" "$other"] (editor/command {:args ["hx" "$path:$line" "$other"]} "/f" 3)))
  (is (= ["vim" "+3" "/f"] (editor/command {:args ["vim" "+$line"]} "/f" 3))))
