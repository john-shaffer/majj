(ns majj.change-view
  "`jj show` for one change, shown as the virtual document
  `majj:change.majj?<root>#<change ID>`. Its state, besides the view's, is
  the :raw-show output it last fetched, its :collapsed-files and
  :collapsed-chunks, and the :show lines (see majj.diff)."
  (:require
   ["vscode" :as vscode]
   [majj.ansi :as ansi]
   [majj.diff :as diff]
   [majj.error :as error]
   [majj.jj :as jj]
   [majj.view :as view]
   [promesa.core :as p]))

(def path "change.majj")

(defn uri-for [root change]
  (.from vscode/Uri #js {:fragment change :path path :query root :scheme view/scheme}))

(defn change
  "The ID of the change the view shows."
  [view]
  (.-fragment ^js (:uri view)))

(defn location-at
  "The file, relative to the root, and 1-based line of it that a line of the
  view shows, as a map of :path and :line."
  [{:keys [state]} line]
  (let [{:keys [diff-lines file-lines]} (:show @state)]
    (if-let [{:keys [chunk-index file line-index]} (get diff-lines line)]
      {:line (diff/new-line-number file chunk-index line-index)
       :path (:path file)}
      (when-let [file (get file-lines line)]
        {:line 1 :path (:path file)}))))

(defn- render-show! [{:keys [state]}]
  (let [{:keys [raw-show] :as s} @state
        text (ansi/build (diff/append-show ansi/builder raw-show
                                           (select-keys s [:collapsed-chunks :collapsed-files])))]
    (swap! state assoc :show (select-keys text [:diff-lines :file-lines :fold-spans]))
    (select-keys text [:lines :spans])))

(defmethod view/render :change [{:keys [root state] :as view}]
  (-> (p/let [raw-show (jj/run-jj root ["show" "--git" (change view)] {:color? true})]
        (swap! state assoc :raw-show raw-show)
        (render-show! view))
      (p/catch (fn [e]
                 (swap! state assoc :raw-show nil :show {})
                 (ansi/build (error/append-error ansi/builder e))))))

(defmethod view/toggle-fold :change [{:keys [state] :as view} line]
  (let [{:keys [header-line key kind]} (get-in @state [:show :fold-spans line])]
    (when (and key (some? (:raw-show @state)))
      (swap! state update (if (= :file kind) :collapsed-files :collapsed-chunks)
             #(if (contains? % key) (disj % key) (conj (or % #{}) key)))
      (view/update! view (render-show! view))
      header-line)))
