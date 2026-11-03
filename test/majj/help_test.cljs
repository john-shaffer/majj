(ns majj.help-test
  (:require
   ["fs" :as fs]
   [clojure.test :refer [deftest is]]
   [majj.help :as help]))

(def ^:private defaults
  (-> (fs/readFileSync "package.json" "utf8")
      js/JSON.parse
      (js->clj :keywordize-keys true)
      (get-in [:contributes :keybindings])))

(defn- key-span [line end]
  {:end end :line line :start 2 :style {:fg {:index 4 :kind :ansi}}})

(deftest default-keybindings-render-the-essential-commands-section
  (let [text (help/render-help defaults)]
    (is (= ["Essential commands"
            "  g        refresh current buffer"
            "  TAB      toggle section at point"
            "  SPC      toggle selection at point"
            "  RET      visit thing at point"
            "  a        absorb change at point"
            "  b        set bookmark on change at point"
            "  c        commit working copy"
            "  d        describe change at point"
            "  e        edit change at point"
            "  k        discard or abandon at point"
            "  n        new change on change at point"
            "  - n      new change with arguments"
            "  r        rebase change at point"
            "  s        split selected changes"
            "  S        squash changes"
            "  X        restore changes"
            "  [        move to previous change"
            "  ]        move to next change"
            "  ctrl+z   undo last operation"
            "  ctrl+y   redo last undone operation"
            "  q        exit / close majj view"]
           (:lines text)))
    (is (= (into [{:end 18 :line 0 :start 0 :style {:bold true}}]
                 (map key-span
                      (range 1 22)
                      [3 5 5 5 3 3 3 3 3 3 3 5 3 3 3 3 3 3 8 8 3]))
           (:spans text)))))

(deftest user-keybindings-override-defaults-and-widen-the-key-column-when-needed
  (let [user (help/parse-keybindings-json "// User overrides
[
  /* remap refresh */
  { \"key\": \"shift+r\", \"command\": \"majj.refresh\" },
  { \"key\": \"ctrl+enter\", \"command\": \"majj.visit\" },
  { \"key\": \"g\", \"command\": \"-majj.refresh\" },
  // Non-majj close bindings are ignored unless scoped to majj.
  { \"key\": \"ctrl+w\", \"command\": \"workbench.action.closeActiveEditor\" },
]")]
    (is (= ["Essential commands"
            "  R           refresh current buffer"
            "  TAB         toggle section at point"
            "  SPC         toggle selection at point"
            "  ctrl+enter  visit thing at point"
            "  a           absorb change at point"
            "  b           set bookmark on change at point"
            "  c           commit working copy"
            "  d           describe change at point"
            "  e           edit change at point"
            "  k           discard or abandon at point"
            "  n           new change on change at point"
            "  - n         new change with arguments"
            "  r           rebase change at point"
            "  s           split selected changes"
            "  S           squash changes"
            "  X           restore changes"
            "  [           move to previous change"
            "  ]           move to next change"
            "  ctrl+z      undo last operation"
            "  ctrl+y      redo last undone operation"
            "  q           exit / close majj view"]
           (:lines (help/render-help defaults user))))))

(deftest display-key-formats-special-keys-like-magit
  (is (= "RET" (help/display-key "enter")))
  (is (= "SPC" (help/display-key "space")))
  (is (= "TAB" (help/display-key "tab")))
  (is (= "A" (help/display-key "shift+a")))
  (is (= "X" (help/display-key "shift-x")))
  (is (= "shift+4" (help/display-key "shift+4")))
  (is (= "?" (help/display-key "shift+/"))))
