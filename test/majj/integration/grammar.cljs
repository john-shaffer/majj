(ns majj.integration.grammar
  (:require
   ["fs" :as fs]
   ["path" :as path]
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.integration.harness :as h :refer [deftest* ok]]
   [promesa.core :as p]))

(defn- tokenize
  "The text and scopes of each line's tokens, from the TextMate libraries VS
  Code itself ships."
  [lines]
  (let [modules (path/join (.. vscode/env -appRoot) "node_modules")
        textmate (js/require (path/join modules "vscode-textmate"))
        oniguruma (js/require (path/join modules "vscode-oniguruma"))
        grammars {"source.diff" (path/join (.. vscode/env -appRoot)
                                           "extensions" "diff" "syntaxes" "diff.tmLanguage.json")
                  "text.jjdescription" (path/join (.-extensionPath (.getExtension vscode/extensions "jdsha.majj"))
                                                  "syntaxes" "jjdescription.tmLanguage.json")}]
    (p/let [_ (.loadWASM oniguruma (.-buffer (fs/readFileSync (path/join modules "vscode-oniguruma"
                                                                         "release" "onig.wasm"))))
            registry (new (.-Registry textmate)
                          #js {:loadGrammar (fn [scope]
                                              (when-let [file (grammars scope)]
                                                (js/Promise.resolve
                                                  (.parseRawGrammar textmate (fs/readFileSync file "utf8") file))))
                               :onigLib (js/Promise.resolve
                                          #js {:createOnigScanner #(new (.-OnigScanner oniguruma) %)
                                               :createOnigString #(new (.-OnigString oniguruma) %)})})
            ^js grammar (.loadGrammar registry "text.jjdescription")]
      (first
        (reduce (fn [[tokens state] line]
                  (let [result (.tokenizeLine grammar line state)]
                    [(conj tokens (mapv (fn [^js t]
                                          {:scopes (vec (.-scopes t))
                                           :text (subs line (.-startIndex t) (.-endIndex t))})
                                        (.-tokens result)))
                     (.-ruleStack result)]))
                [[] (.-INITIAL textmate)]
                lines)))))

(deftest*
  "description editors highlight JJ: lines, long subjects, and the diff below ignore-rest"
  (fn []
    (let [long-line (str (str/join (repeat 50 "x")) (str/join (repeat 22 "y")) "z")
          lines [long-line
                 ""
                 "JJ: This commit contains the following changes:"
                 "JJ:     A added.txt"
                 "JJ:     M modified.txt"
                 "JJ:     D deleted.txt"
                 "JJ: ignore-rest"
                 "JJ: Everything below it will be ignored."
                 "diff --git a/added.txt b/added.txt"
                 "@@ -0,0 +1,1 @@"
                 "+added"
                 "JJ: Lines starting with \"JJ:\" (like this one) will be removed."]]
      (p/let [tokens (tokenize lines)]
        (let [scopes-of (fn [line text]
                          (let [token (first (filter #(str/includes? (:text %) text) (tokens line)))]
                            (ok token (str "no token with " (pr-str text) " in " (pr-str (tokens line))))
                            (:scopes token)))
              has? (fn [line text scope] (some #{scope} (scopes-of line text)))
              has-prefix? (fn [line text prefix]
                            (some #(str/starts-with? % prefix) (scopes-of line text)))]
          (ok (has? 0 "yyy" "invalid.deprecated.line-too-long.jjdescription"))
          (ok (has? 0 "z" "invalid.illegal.line-too-long.jjdescription"))
          (ok (not (has-prefix? 0 "xxx" "invalid")))
          (ok (has? 2 "JJ:" "comment.line.jjdescription"))
          (ok (has? 3 "A added.txt" "markup.inserted.jjdescription"))
          (ok (has? 4 "M modified.txt" "markup.changed.jjdescription"))
          (ok (has? 5 "D deleted.txt" "markup.deleted.jjdescription"))
          (doseq [line [6 7 11]]
            (ok (has? line "JJ:" "comment.line.jjdescription") (lines line)))
          (ok (has-prefix? 9 "@@" "meta.diff.range"))
          (ok (has-prefix? 10 "added" "markup.inserted.diff")))))))
