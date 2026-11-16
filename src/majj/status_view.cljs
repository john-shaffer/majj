(ns majj.status-view
  "The status buffer for one jj workspace, shown as the virtual document
  `majj:status.majj?<root>`. Its state, besides the view's, is the view state
  of majj.status, its :expanded-elisions (changes whose elided ancestors tab
  has expanded), the :raw data it last fetched, and the :status formatted
  from them."
  (:require
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.ansi :as ansi]
   [majj.config :as config]
   [majj.diff :as diff]
   [majj.jj :as jj]
   [majj.status :as status]
   [majj.view :as view]
   [majj.working-copy :as working-copy]
   [promesa.core :as p]))

(def path "status.majj")

(defn uri-for [root]
  (.from vscode/Uri #js {:path path :query root :scheme view/scheme}))

(defn- with-elisions
  "`revset` plus, for each change in `expanded`, the changes between it and
  its ancestors in `revset`, which the graph would otherwise elide. Also
  returns which expanded change each of those is shown for."
  [root revset expanded]
  (if (empty? expanded)
    {:revealed-by {} :revset revset}
    (p/let [base-revset (or revset (jj/config-get root "revsets.log"))
            base (str "(" base-revset ")")
            revealed (p/all (for [change expanded]
                              (p/let [ids (jj/entry-ids root (str (status/elided-revset base change)
                                                                  " ~ " base))]
                                (map #(vector % change) ids))))]
      {:revealed-by (into {} cat revealed)
       :revset (str/join " | " (cons base (map #(status/elided-revset base %) expanded)))})))

(defn- fetch-status-data [root expanded-elisions]
  (let [{:keys [limit recent-changes revset]} (config/get-config)]
    ;; `jj status` snapshots the working copy, so diff and log can skip doing
    ;; it again.
    (p/let [[status-text base-revset log-template]
            (p/all [(jj/run-jj root ["status"] {:color? true})
                    (if (seq revset) revset (jj/graph-revset root recent-changes))
                    (jj/config-get root "templates.log")])
            {log-revset :revset revealed-by :revealed-by}
            (with-elisions root base-revset expanded-elisions)
            log-args (cond-> ["log" "--ignore-working-copy" "-T" (status/marked-template log-template)]
                       log-revset (conj "-r" log-revset)
                       (pos? limit) (conj "--limit" (str limit)))
            files? (seq (working-copy/working-copy-files (ansi/strip-ansi status-text)))
            [log diff-text] (p/all [(jj/run-jj root log-args {:color? true})
                                    (if files?
                                      (jj/run-jj root ["diff" "--git" "--ignore-working-copy"]
                                                 {:color? true})
                                      "")])]
      {:diff diff-text
       :log log
       :revealed-by revealed-by
       :revset revset
       :status status-text})))

(defn- show-status! [{:keys [state]} formatted]
  (swap! state assoc :status formatted)
  (:text formatted))

(defn- reformat! [{:keys [state] :as view}]
  (view/update! view (show-status! view (status/format-status (:raw @state) @state))))

(defmethod view/render :status [{:keys [root state] :as view}]
  (-> (p/let [raw (fetch-status-data root (:expanded-elisions @state))]
        (swap! state #(-> % (status/prune raw) (assoc :raw raw)))
        (show-status! view (status/format-status raw @state)))
      (p/catch (fn [e]
                 (swap! state dissoc :raw)
                 (show-status! view (status/error-status root e))))))

(defn- status-at [{:keys [state]} k line]
  (get-in @state [:status k line]))

(defn change-at
  "The ID of the change shown on a line of the change graph."
  [view line]
  (status-at view :changes line))

(defn file-at
  "The working copy file shown on a line (see majj.working-copy)."
  [view line]
  (status-at view :files line))

(defn location-at
  "The working copy file, relative to the root, and 1-based line of it that
  a diff line shows, as a map of :path and :line."
  [view line]
  (when-let [{:keys [chunk-index file line-index]} (status-at view :diff-lines line)]
    {:line (diff/new-line-number file chunk-index line-index)
     :path (:path file)}))

(defn files-in
  "See majj.status/files-in."
  [{:keys [state]} start end]
  (status/files-in (:status @state) start end))

(defn changes-in
  "See majj.status/changes-in."
  [{:keys [state]} start end]
  (status/changes-in (:status @state) start end))

(defn diff-for
  "The working copy's diff of the file at `path`."
  [{:keys [state]} path]
  (get-in @state [:status :diffs path]))

(defn discarded-lines-in
  "See majj.status/discarded-lines-in."
  [{:keys [state]} start end]
  (status/discarded-lines-in (:status @state) start end))

(defn- toggle [s k]
  (if (contains? s k) (disj s k) (conj (or s #{}) k)))

(defmethod view/toggle-fold :status [{:keys [state] :as view} line]
  (let [elided (status-at view :elisions line)
        revealed-by (status-at view :revealed line)]
    (if (or elided revealed-by)
      (do (swap! state update :expanded-elisions
                 #(if elided (conj (or % #{}) elided) (disj % revealed-by)))
          (view/refresh view)
          nil)
      (let [{:keys [header-line key kind]} (status-at view :fold-spans line)]
        (when (and key (:raw @state))
          (swap! state update (if (= :file kind) :expanded-files :collapsed-chunks) toggle key)
          (reformat! view)
          header-line)))))

(defn toggle-select!
  "Toggles the selection of lines `start` to `end`."
  [{:keys [state] :as view} start end]
  (when (:raw @state)
    (swap! state update :selected status/toggle-select (:status @state) start end)
    (reformat! view)))

(defn selected-files
  "See majj.status/selected-files."
  [{:keys [state]}]
  (status/selected-files (:selected @state) (:status @state)))

(defn clear-selection! [{:keys [state]}]
  (swap! state assoc :selected {}))
