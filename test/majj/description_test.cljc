(ns majj.description-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.description :as description]))

(deftest a-description-needs-text-outside-jj-lines-and-above-ignore-rest
  (is (not (description/described? "\nJJ: comment\n  \n")))
  (is (not (description/described? "JJ: ignore-rest\nbelow\n")))
  (is (description/described? "Subject\nJJ: ignore-rest\n")))

(deftest the-draft-template-gets-the-diff-after-an-ignore-rest-line
  (is (= ["commit" "--config" "ui.editor=[\"node\",\"helper.js\"]"
          "--config" (str "templates.draft_commit_description="
                          "\"concat(t, \\\"\\\\nJJ: ignore-rest\\\\n"
                          "JJ: Do not modify or remove the line above.\\\\n"
                          "JJ: Everything below it will be ignored.\\\\n\\\", "
                          "self.diff().git())\"")
          "--" "x"]
         (description/editor-args ["commit" "--" "x"] ["node" "helper.js"] "t")))
  (is (= "has ignore-rest" (description/with-diff "has ignore-rest"))))
