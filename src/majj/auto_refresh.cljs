(ns majj.auto-refresh
  "jj has no command to subscribe to repository changes (its
  fsmonitor/watchman support only speeds up snapshotting), so \"watch\" mode
  watches the files jj itself uses instead:
  - `.jj/repo/op_heads/heads` changes whenever any jj operation completes,
    whether it came from majj, the CLI, or another tool.
  - working copy files: jj only notices edits when it snapshots, which the
    status refresh does, so file changes trigger a refresh as well.
  A refresh that snapshots new edits creates an operation, which triggers one
  more refresh; that one finds nothing new, so it settles."
  (:require
   ["fs" :as fs]
   ["path" :as path]
   ["vscode" :as vscode]
   [majj.jj :as jj]))

(def ^:private debounce-ms 200)

(defn create
  "Auto refresh for the workspace at `root`, calling `trigger` to refresh."
  [root trigger]
  {:disposables (atom [])
   :root root
   :trigger trigger})

(defn- add-disposable! [{:keys [disposables]} f]
  (swap! disposables conj f))

(defn dispose! [{:keys [disposables]}]
  (doseq [f @disposables]
    (f))
  (reset! disposables []))

(defn- watch! [{:keys [root trigger] :as auto-refresh}]
  (let [timer (atom nil)
        debounced (fn [& _]
                    (js/clearTimeout @timer)
                    (reset! timer (js/setTimeout trigger debounce-ms)))]
    (add-disposable! auto-refresh #(js/clearTimeout @timer))
    (try
      (let [op-heads (fs/watch (path/join (jj/repo-dir root) "op_heads" "heads") debounced)]
        (.on op-heads "error" #(.close op-heads))
        (add-disposable! auto-refresh #(.close op-heads)))
      (catch :default e
        (js/console.warn (str "majj: cannot watch jj operations in " root ":") e)))
    (let [^js files (.createFileSystemWatcher
                      vscode/workspace
                      (vscode/RelativePattern. (.file vscode/Uri root) "**/*"))
          on-file (fn [^js uri]
                    ;; jj's own bookkeeping (and git's, in colocated repos)
                    ;; changes on every refresh.
                    (let [first-part (aget (.split (path/relative root (.-fsPath uri)) path/sep) 0)]
                      (when-not (#{".git" ".jj"} first-part)
                        (debounced))))]
      (doseq [^js disposable [files
                              (.onDidCreate files on-file)
                              (.onDidChange files on-file)
                              (.onDidDelete files on-file)]]
        (add-disposable! auto-refresh #(.dispose disposable))))))

(defn start!
  "Starts refreshing in `mode`: \"off\", \"poll\", or \"watch\"."
  [{:keys [trigger] :as auto-refresh} mode poll-interval-seconds]
  (dispose! auto-refresh)
  (case mode
    "poll" (let [timer (js/setInterval trigger (* 1000 poll-interval-seconds))]
             (add-disposable! auto-refresh #(js/clearInterval timer)))
    "watch" (watch! auto-refresh)
    nil))
