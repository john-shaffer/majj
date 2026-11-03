(ns majj.menu
  "Menus of options and actions, chosen by typing their keys, like magit's
  transient menus."
  (:require
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.prompt :as prompt]
   [promesa.core :as p]))

(defn- items [sections]
  (into-array
    (mapcat (fn [{:keys [entries title]}]
              (cons #js {:kind (.-Separator vscode/QuickPickItemKind) :label title}
                    (for [{:keys [description keys value] :as entry} entries]
                      #js {:description (if (nil? value)
                                          description
                                          (str description "  " value))
                           :entry entry
                           :label (str/join " " keys)})))
            sections)))

(defn show-menu
  "Shows a menu where typing an entry's key, or enter on it, chooses it.
  `sections` are maps of :title and :entries, each a map of :keys that choose
  it, its :description, and the current :value of an option, if any.
  Resolves with the entry's first key, or nil if the menu is closed with
  escape or `q`."
  [title sections]
  (p/create
    (fn [resolve _]
      (let [settled? (atom false)
            ^js quick-pick (.createQuickPick vscode/window)
            entries (mapcat :entries sections)
            close (atom nil)
            subscriptions (atom [])
            finish (fn [k]
                     (when-not @settled?
                       (reset! settled? true)
                       (@close)
                       (.hide quick-pick)
                       (resolve k)))
            choose (fn [input]
                     (if-let [entry (first (filter #(some #{input} (:keys %)) entries))]
                       (finish (first (:keys entry)))
                       (when (= "q" input)
                         (finish nil))))]
        (set! (.-title quick-pick) title)
        (set! (.-placeholder quick-pick) "Type a key")
        (set! (.-items quick-pick) (items sections))
        (reset! close (prompt/open-prompt {:answer choose :title title}))
        (reset! subscriptions
                [(.onDidChangeValue quick-pick
                                    (fn [value]
                                      (when (seq value)
                                        (set! (.-value quick-pick) "")
                                        (choose value))))
                 (.onDidAccept quick-pick
                               (fn []
                                 (when-let [entry (some-> (first (.-activeItems quick-pick)) .-entry)]
                                   (finish (first (:keys entry))))))
                 (.onDidHide quick-pick
                             (fn []
                               (doseq [^js s @subscriptions]
                                 (.dispose s))
                               (.dispose quick-pick)
                               (finish nil)))])
        (.show quick-pick)))))
