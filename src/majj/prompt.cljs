(ns majj.prompt
  "Prompts for input, which tests can read and answer as if typed."
  (:require
   ["vscode" :as vscode]
   [clojure.string :as str]
   [promesa.core :as p]))

;; The open prompt, if any: a map of its :title and :answer, a function of
;; the input to answer it with.
(defonce ^:private active (atom nil))

(defn active-prompt []
  @active)

(defn open-prompt
  "Makes `prompt` the open one until the returned function is called."
  [prompt]
  (reset! active prompt)
  (fn []
    (swap! active #(if (identical? % prompt) nil %))))

(defn prompt-input
  "Asks for a line of text, resolving with it trimmed, or nil if canceled."
  ([prompt] (prompt-input prompt {}))
  ([prompt {:keys [value]}]
   (p/create
     (fn [resolve _]
       (let [settled? (atom false)
             ^js input-box (.createInputBox vscode/window)
             close (atom nil)
             finish (fn [value]
                      (when-not @settled?
                        (reset! settled? true)
                        (@close)
                        (.hide input-box)
                        (resolve (some-> value str/trim))))
             accept-sub (.onDidAccept input-box #(finish (.-value input-box)))
             hide-sub (atom nil)]
         (set! (.-prompt input-box) prompt)
         (set! (.-value input-box) (or value ""))
         (reset! close (open-prompt {:answer finish :title prompt}))
         (reset! hide-sub (.onDidHide input-box
                                      (fn []
                                        (.dispose accept-sub)
                                        (.dispose ^js @hide-sub)
                                        (.dispose input-box)
                                        (finish nil))))
         (.show input-box))))))
