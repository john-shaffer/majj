(ns majj.config
  (:require
   ["vscode" :as vscode]
   [clojure.string :as str]))

(defn get-config
  "majj's settings: :auto-refresh-mode (\"off\", \"poll\", or \"watch\"),
  :jj-path, :limit, :poll-interval-seconds, :recent-changes, and :revset."
  []
  (let [config (.getConfiguration vscode/workspace "majj")]
    {:auto-refresh-mode (.get config "autoRefresh.mode" "watch")
     :jj-path (or (not-empty (.get config "jjPath")) "jj")
     :limit (.get config "status.limit" 50)
     :poll-interval-seconds (max 1 (.get config "autoRefresh.pollInterval" 5))
     :recent-changes (.get config "status.recentChanges" 10)
     :revset (str/trim (or (.get config "status.revset" "") ""))}))
