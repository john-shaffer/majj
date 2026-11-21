(ns majj.menu
  "Menus of options and actions, chosen by typing their keys, like magit's
  transient menus."
  (:require
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.menus :as menus]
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
  "Shows `menu` (see majj.menus), where typing an entry's key, or enter on
  it, chooses it. Resolves with the entry's :id, or nil if the menu is closed
  with escape or `q`. Answering the prompt with an entry's ID chooses it too,
  for tests to choose entries without keys."
  [{:keys [sections title] :as menu}]
  (p/create
    (fn [resolve _]
      (let [settled? (atom false)
            ^js quick-pick (.createQuickPick vscode/window)
            close (atom nil)
            subscriptions (atom [])
            finish (fn [k]
                     (when-not @settled?
                       (reset! settled? true)
                       (@close)
                       (.hide quick-pick)
                       (resolve k)))
            choose (fn [input]
                     (if-let [entry (or (menus/entry-for-key menu input)
                                        (first (filter #(= input (name (:id %))) (menus/entries menu))))]
                       (finish (:id entry))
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
                                   (finish (:id entry)))))
                 (.onDidHide quick-pick
                             (fn []
                               (doseq [^js s @subscriptions]
                                 (.dispose s))
                               (.dispose quick-pick)
                               (finish nil)))])
        (.show quick-pick)))))
