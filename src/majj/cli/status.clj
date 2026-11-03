(ns majj.cli.status
  "Fetches the jj output that the status view shows (see majj.status)."
  (:require
   [clojure.string :as str]
   [majj.ansi :as ansi]
   [majj.cli.jj :as jj]
   [majj.status :as status]
   [majj.working-copy :as working-copy]))

;; The extension's default settings, which the CLI doesn't make configurable
;; yet.
(def ^:private limit 50)
(def ^:private recent-changes 10)

(defn- with-elisions
  "`revset` plus, for each change in `expanded`, the changes between it and
  its ancestors in `revset`, which the graph would otherwise elide. Also
  returns which expanded change each of those is shown for."
  [root revset expanded]
  (if (empty? expanded)
    {:revealed-by {} :revset revset}
    (let [base (str "(" (or revset (jj/config-get root "revsets.log")) ")")]
      {:revealed-by (into {}
                          (for [change expanded
                                id (jj/entry-ids root (str (status/elided-revset base change) " ~ " base))]
                            [id change]))
       :revset (str/join " | " (cons base (map #(status/elided-revset base %) expanded)))})))

(defn fetch-status-data
  "The data for majj.status/format-status."
  ([root] (fetch-status-data root #{}))
  ([root expanded-elisions]
   ;; `jj status` snapshots the working copy, so the rest can skip doing it
   ;; again.
   (let [status-text (jj/run-jj root ["status"] {:color? true})
         base-revset (future (jj/graph-revset root recent-changes))
         log-template (future (jj/config-get root "templates.log"))
         {log-revset :revset revealed-by :revealed-by}
         (with-elisions root @base-revset expanded-elisions)
         log (future (jj/run-jj root (cond-> ["log" "--ignore-working-copy"
                                              "-T" (status/marked-template @log-template)
                                              "--limit" (str limit)]
                                       log-revset (conj "-r" log-revset))
                                {:color? true}))
         diff-text (if (seq (working-copy/working-copy-files (ansi/strip-ansi status-text)))
                     (jj/run-jj root ["diff" "--git" "--ignore-working-copy"] {:color? true})
                     "")]
     {:diff diff-text
      :log @log
      :revealed-by revealed-by
      :revset ""
      :status status-text})))
