(ns majj.view
  "Virtual documents rendered from jj output, kept up to date while visible.

  A view is a map of :kind (:change, :help, :jj-help, or :status), :uri, its
  :root (the uri's query, the workspace root), :on-did-update, called with the
  view when its content changes, and :state, an atom of its :content (styled
  text), whether it's :loaded?, and what each kind of view keeps."
  (:require
   ["vscode" :as vscode]
   [majj.async :as async]
   [majj.auto-refresh :as auto-refresh]
   [majj.config :as config]
   [promesa.core :as p]))

(def scheme
  "The URI scheme of majj's virtual documents. Their query is the workspace
  root."
  "majj")

(defmulti render
  "A promise of the view's freshly rendered styled text."
  :kind)

(defmulti toggle-fold
  "Toggles the foldable section at `line`, if any, returning the header line
  of the toggled section so the cursor can stay on it when collapsing."
  (fn [view _line] (:kind view)))

(defmethod toggle-fold :default [_ _] nil)

(defmulti configure
  "Applies the settings to the view."
  :kind)

(declare request-refresh)

(defmethod configure :default [{:keys [auto-refresh root] :as view}]
  (let [instance (or @auto-refresh
                     (reset! auto-refresh (auto-refresh/create root #(request-refresh view))))
        {:keys [auto-refresh-mode poll-interval-seconds]} (config/get-config)]
    (auto-refresh/start! instance auto-refresh-mode poll-interval-seconds)))

(defn create [kind ^js uri on-did-update & {:as extra}]
  (doto (merge {:auto-refresh (atom nil)
                :kind kind
                :on-did-update on-did-update
                :root (.-query uri)
                :state (atom {:content {:lines ["Loading…"] :spans []}
                              :loaded? false})
                :uri uri}
               extra)
    configure))

(defn content [view]
  (:content @(:state view)))

(defn loaded? [view]
  (:loaded? @(:state view)))

(defn uri-string [view]
  (.toString ^js (:uri view)))

(defn refresh
  "Re-runs jj. Requests made while a refresh is running are coalesced into
  one more run."
  [{:keys [on-did-update state] :as view}]
  (if-let [running (:running @state)]
    (do (swap! state assoc :rerun? true)
        running)
    (letfn [(run []
              (swap! state assoc :rerun? false)
              (p/let [content (render view)]
                (swap! state assoc :content content)
                (when (:rerun? @state)
                  (run))))]
      (let [running (async/finally (run)
                      (fn []
                        (swap! state assoc :loaded? true :running nil)
                        (on-did-update view)))]
        (swap! state assoc :running running :stale? false)
        running))))

(defn- visible? [view]
  (some #(= (uri-string view) (.toString (.. ^js % -document -uri)))
        (.-visibleTextEditors vscode/window)))

(defn request-refresh
  "Refreshes now if the view is on screen, otherwise when it next becomes
  visible."
  [view]
  (if (visible? view)
    (refresh view)
    (swap! (:state view) assoc :stale? true)))

(defn on-did-become-visible [view]
  (when (:stale? @(:state view))
    (refresh view)))

(defn update!
  "Shows `content` in the view, returning it."
  [{:keys [on-did-update state] :as view} content]
  (swap! state assoc :content content)
  (on-did-update view)
  content)

(defn dispose! [view]
  (some-> @(:auto-refresh view) auto-refresh/dispose!))
