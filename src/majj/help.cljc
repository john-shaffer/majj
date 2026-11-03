(ns majj.help
  "Renders help.majj from package.json's default keybindings and any user
  overrides in keybindings.json. A keybinding is a map of :command, :key, and
  :when."
  (:require
   [clojure.string :as str]
   [majj.ansi :as ansi]))

(def ^:private header-style {:bold true})
(def ^:private key-style {:fg {:kind :ansi :index 4}})

(def ^:private essential
  [["majj.refresh" "refresh current buffer"]
   ["majj.toggleFold" "toggle section at point"]
   ["majj.toggleSelect" "toggle selection at point"]
   ["majj.visit" "visit thing at point"]
   ["majj.absorb" "absorb change at point"]
   ["majj.bookmark" "set bookmark on change at point"]
   ["majj.commit" "commit working copy"]
   ["majj.describe" "describe change at point"]
   ["majj.edit" "edit change at point"]
   ["majj.discard" "discard or abandon at point"]
   ["majj.new" "new change on change at point"]
   ["majj.newMenu" "new change with arguments"]
   ["majj.rebase" "rebase change at point"]
   ["majj.split" "split selected changes"]
   ["majj.squash" "squash changes"]
   ["majj.restore" "restore changes"]
   ["majj.prev" "move to previous change"]
   ["majj.next" "move to next change"]
   ["majj.undo" "undo last operation"]
   ["majj.redo" "redo last undone operation"]
   ["workbench.action.closeActiveEditor" "exit / close majj view"]])

(defn display-key
  "`key` as magit would show it."
  [key]
  (cond
    (re-matches #"shift[+-][a-zA-Z]" key) (str/upper-case (subs key 6))
    (= "enter" key) "RET"
    (= "space" key) "SPC"
    (= "tab" key) "TAB"
    (#{"shift+-" "shift+/"} key) "?"
    :else key))

(defn strip-jsonc
  "JSON with Comments (`keybindings.json`) as JSON: without comments or
  trailing commas."
  [jsonc]
  (-> jsonc
      (str/replace #"\"(?:\\.|[^\"\\])*\"|//[^\n]*|/\*[\s\S]*?\*/"
                   #(if (str/starts-with? % "\"") % ""))
      (str/replace #",\s*([\]}])" "$1")))

(defn resolve-bindings
  "A map of command to the key shown for it."
  ([defaults] (resolve-bindings defaults []))
  ([defaults user]
   (as-> {} bindings
     (reduce (fn [bindings {:keys [command key]}]
               (if (and command (seq key))
                 (assoc bindings command (display-key key))
                 bindings))
             bindings
             defaults)
     (reduce (fn [bindings {:keys [command key when]}]
               (if (and (string? command)
                        (not (str/starts-with? command "-"))
                        (string? key)
                        (seq key)
                        ;; For non-majj commands (such as
                        ;; workbench.action.closeActiveEditor), only pick up
                        ;; bindings scoped to majj views.
                        (or (str/starts-with? command "majj.")
                            (and (string? when) (str/includes? when "majj"))))
                 (assoc bindings command (display-key key))
                 bindings))
             bindings
             (filter map? user)))))

(defn render-help
  ([defaults] (render-help defaults []))
  ([defaults user]
   (let [bindings (resolve-bindings defaults user)
         rows (filter #(contains? bindings (first %)) essential)
         width (apply max 9 (map #(+ 2 (count (bindings (first %)))) rows))]
     (ansi/build
       (reduce (fn [b [command description]]
                 (let [k (bindings command)]
                   (-> b
                       (ansi/append "  ")
                       (ansi/append k key-style)
                       (ansi/append (str/join (repeat (- width (count k)) " ")))
                       (ansi/append description)
                       ansi/newline*)))
               (-> ansi/builder
                   (ansi/append "Essential commands" header-style)
                   ansi/newline*)
               rows)))))

#?(:cljs
   (defn parse-keybindings-json
     "The keybindings in a JSON with Comments (`keybindings.json`) array.
     Malformed files give none, so that help still renders with defaults."
     [jsonc]
     (try
       (let [parsed (js->clj (js/JSON.parse (strip-jsonc jsonc)) :keywordize-keys true)]
         (if (vector? parsed) parsed []))
       (catch :default _ []))))
