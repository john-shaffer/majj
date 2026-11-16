(ns majj.revision-picker
  "Picks a change from the change graph, or a typed revset."
  (:require
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.config :as config]
   [majj.error :as error]
   [majj.jj :as jj]
   [majj.jj-args :as jj-args]
   [majj.prompt :as prompt]
   [promesa.core :as p]))

;; One line of JSON per change: [entry ID, change ID, commit ID, bookmarks,
;; description, author, age].
(def ^:private change-template
  (str "\"[\" ++ "
       (str/join " ++ \",\" ++ "
                 [(str jj-args/entry-id ".escape_json()")
                  "stringify(change_id.shortest(8)).escape_json()"
                  "stringify(commit_id.shortest(8)).escape_json()"
                  "stringify(bookmarks.map(|b| b.name() ++ if(b.remote(), \"@\" ++ b.remote())).join(\" \")).escape_json()"
                  "description.first_line().escape_json()"
                  "stringify(author.email()).escape_json()"
                  "stringify(committer.timestamp().ago()).escape_json()"])
       " ++ \"]\\n\""))

(defn- log-changes [root revset limit]
  (p/let [out (jj/run-jj root (cond-> ["log" "--no-graph" "--ignore-working-copy" "-T" change-template]
                                revset (conj "-r" revset)
                                (pos? limit) (conj "--limit" (str limit))))]
    (vec (for [line (str/split-lines out)
               :when (seq line)
               :let [[id change-id commit-id bookmarks description author age]
                     (js->clj (js/JSON.parse line))]]
           {:age age
            :author author
            :bookmarks bookmarks
            :change-id change-id
            :commit-id commit-id
            :description description
            :id id}))))

(def ^:private check "$(check) ")

(defn- change-item
  "A quick pick item for a change. Once picked, it's labeled with its first
  bookmark containing `label-match`, if given, or else its first bookmark or
  its change ID."
  [{:keys [age author bookmarks change-id commit-id id] :as change}
   selected always-show? & [label-match]]
  (let [names (remove str/blank? (str/split bookmarks #" "))
        name (or (when label-match
                   (some #(when (str/includes? (str/lower-case %) (str/lower-case label-match)) %) names))
                 (first names))
        description (or (not-empty (:description change)) "(no description set)")]
    #js {:alwaysShow always-show?
         :description (if (seq bookmarks) (str bookmarks "  " description) description)
         :detail (str author "  " age "  " commit-id)
         :label (str (when (contains? selected id) check) change-id)
         :revision {:label (or name change-id)
                    :revset id}}))

(defn- separator [label]
  #js {:kind (.-Separator vscode/QuickPickItemKind) :label label})

(defn- revision-of [^js item]
  (some-> item .-revision))

(defn pick-revision
  "Lets the user pick a change from the change graph, matching on its IDs,
  bookmarks, description, and author, or type a revset, whose changes are
  shown as it's typed. Revisions in `selected` are marked with a check.
  Resolves with a revision (see majj.new-options), or nil."
  [root title selected]
  (p/create
    (fn [resolve _]
      (let [settled? (atom false)
            selected-revsets (set (map :revset selected))
            ^js quick-pick (.createQuickPick vscode/window)
            graph-items (atom [])
            revset-items (atom [])
            ;; Selected revsets that aren't changes in the graph, such as
            ;; typed ones.
            other-selected (fn []
                             (let [shown (set (map #(:revset (revision-of %)) @graph-items))
                                   others (remove #(shown (:revset %)) selected)]
                               (when (seq others)
                                 (cons (separator "Selected")
                                       (for [revision others]
                                         #js {:label (str check (:label revision))
                                              :revision revision})))))
            render (fn []
                     (let [revset-ids (set (map #(:revset (revision-of %)) @revset-items))]
                       (set! (.-items quick-pick)
                             (into-array
                               (concat @revset-items
                                       (other-selected)
                                       (when (seq @revset-items) [(separator "Changes")])
                                       (remove #(revset-ids (:revset (revision-of %))) @graph-items))))))
            {:keys [limit recent-changes revset]} (config/get-config)
            loaded (-> (p/let [graph-revset (if (seq revset)
                                              revset
                                              (jj/graph-revset root recent-changes))
                               graph (log-changes root graph-revset limit)]
                         (reset! graph-items (mapv #(change-item % selected-revsets false) graph)))
                       (p/catch (fn [e]
                                  (.showErrorMessage vscode/window (str "majj: " (error/message e)))
                                  nil))
                       (p/then (fn [_]
                                 (set! (.-busy quick-pick) false)
                                 (render))))
            ;; The latest evaluation of the typed text as a revset.
            evaluated (atom (p/resolved nil))
            generation (atom 0)
            evaluate (fn [text]
                       (let [current (swap! generation inc)]
                         (reset! evaluated
                                 (p/let [revset-matches (if (seq text)
                                                          (-> (p/let [changes (log-changes root text 50)
                                                                      n (count changes)]
                                                                (concat [(separator (str "Revset " text))]
                                                                        (when (> n 1)
                                                                          [#js {:alwaysShow true
                                                                                :description (str "all " n (when (= 50 n) "+")
                                                                                                  " changes in the revset")
                                                                                :label text
                                                                                :revision {:label text :revset text}}])
                                                                        (map #(change-item % selected-revsets true) changes)))
                                                              ;; Not a valid revset (yet), so just match the
                                                              ;; changes in the graph.
                                                              (p/catch (constantly [])))
                                                          [])
                                         bookmark-matches (if (seq text)
                                                            (-> (log-changes root (jj-args/bookmark-revset text) 50)
                                                                (p/catch (constantly [])))
                                                            [])
                                         items (let [shown (set (keep #(:revset (revision-of %)) revset-matches))
                                                     changes (remove #(shown (:id %)) bookmark-matches)]
                                                 (concat revset-matches
                                                         (when (seq changes)
                                                           (cons (separator (str "Bookmarks matching " text))
                                                                 (map #(change-item % selected-revsets true text) changes)))))
                                         _ loaded]
                                   (when (= current @generation)
                                     (reset! revset-items (vec items))
                                     (render))))))
            close (atom nil)
            finish (fn [revision]
                     (when-not @settled?
                       (reset! settled? true)
                       (@close)
                       (.hide quick-pick)
                       (resolve revision)))
            ;; Takes the highlighted change, or else the text as a revset.
            accept (fn []
                     (let [text (str/trim (.-value quick-pick))]
                       (finish (or (revision-of (first (.-activeItems quick-pick)))
                                   (when (seq text) {:label text :revset text})))))
            timer (atom nil)
            subscriptions (atom [])]
        (set! (.-title quick-pick) title)
        (set! (.-placeholder quick-pick) "Type to match changes, or a revset")
        (set! (.-matchOnDescription quick-pick) true)
        (set! (.-matchOnDetail quick-pick) true)
        (set! (.-busy quick-pick) true)
        (reset! close
                (prompt/open-prompt
                  {;; Types `input`, then takes what the typed revset matches,
                   ;; without depending on which item VS Code highlights.
                   :answer (fn [input]
                             (let [text (str/trim input)]
                               (set! (.-value quick-pick) input)
                               (evaluate text)
                               (p/then @evaluated
                                       (fn [_]
                                         (finish (or (some revision-of @revset-items)
                                                     {:label text :revset text}))))))
                   :title title}))
        (reset! subscriptions
                [(.onDidChangeValue quick-pick
                                    (fn [value]
                                      (js/clearTimeout @timer)
                                      (reset! timer (js/setTimeout #(evaluate (str/trim value)) 150))))
                 (.onDidAccept quick-pick #(p/then @evaluated (fn [_] (accept))))
                 (.onDidHide quick-pick
                             (fn []
                               (js/clearTimeout @timer)
                               (doseq [^js s @subscriptions]
                                 (.dispose s))
                               (.dispose quick-pick)
                               (finish nil)))])
        (.show quick-pick)))))
