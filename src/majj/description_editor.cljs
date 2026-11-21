(ns majj.description-editor
  "Edits descriptions for jj in VS Code tabs. jj's editor is set to
  editorHelper.js, run by this extension host's own executable, so it works
  the same whatever the editor's binary is called and needs no CLI.

  An editor is a map of :sessions, an atom of open descriptions by URI, each a
  function resolving it with whether to let jj use it, and the :tab-listener
  that finishes a session when its tab closes."
  (:require
   ["crypto" :as crypto]
   ["fs" :as fs]
   ["net" :as net]
   ["os" :as os]
   ["path" :as path]
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.async :as async]
   [majj.description :as description]
   [majj.error :as error]
   [majj.jj :as jj]
   [promesa.core :as p]))

(defn create []
  (let [sessions (atom {})]
    {:sessions sessions
     :tab-listener (.onDidChangeTabs
                     (.-tabGroups vscode/window)
                     (fn [^js e]
                       ;; Like closing the editor jj waits on, closing the tab
                       ;; finishes with what was saved.
                       (doseq [^js tab (.-closed e)
                               :when (instance? vscode/TabInputText (.-input tab))]
                         (when-let [resolve (get @sessions (.toString (.. tab -input -uri)))]
                           (resolve true)))))}))

(defn- edit!
  "Opens the description at `uri` and waits for it to be finished or
  cancelled, resolving with whether jj should use it."
  [{:keys [sessions]} ^js uri allow-empty?]
  (let [hint (.setStatusBarMessage vscode/window "Type C-c C-c to finish, or C-c C-k to cancel")
        k (.toString uri)
        done (p/create (fn [resolve _] (swap! sessions assoc k resolve)))]
    (async/finally
      (p/let [^js editor (.showTextDocument vscode/window uri #js {:preview false})
              _ (set! (.-selection editor) (vscode/Selection. 0 0 0 0))
              finished? done]
        (cond
          (not finished?) false
          allow-empty? true
          ;; jj would otherwise go ahead with an empty description.
          :else (p/let [saved (.readFile fs/promises (.-fsPath uri) "utf8")]
                  (description/described? saved))))
      (fn []
        (.dispose hint)
        (swap! sessions dissoc k)))))

(defn- serve
  "A server that edits each description jj's editor sends it, setting
  `cancelled?` if one is cancelled."
  [editor allow-empty? cancelled?]
  (net/createServer
    (fn [^js connection]
      (let [request (atom "")]
        (.setEncoding connection "utf8")
        (letfn [(on-data [data]
                  (swap! request str data)
                  (when-let [end (str/index-of @request "\n")]
                    (.off connection "data" on-data)
                    (p/let [finished? (-> (edit! editor (.file vscode/Uri (subs @request 0 end)) allow-empty?)
                                          (p/catch (fn [e]
                                                     ;; Reply anyway, or jj would wait forever.
                                                     (.showErrorMessage vscode/window
                                                                        (str "majj: " (error/message e)))
                                                     false)))]
                      (when-not finished?
                        (reset! cancelled? true))
                      (.end connection (if finished? "finish\n" "cancel\n")))))]
          (.on connection "data" on-data))))))

(defn run-with-editor
  "Runs jj with `args`, editing any description jj asks for in a tab, below
  which the diff of the commit being described is shown. Resolves to false
  if the edit was cancelled, which finishing with an empty description counts
  as unless :allow-empty?. :global-args go before jj's subcommand."
  ([editor cwd args] (run-with-editor editor cwd args {}))
  ([editor cwd args {:keys [allow-empty? global-args]}]
   (p/let [windows? (= "win32" js/process.platform)
           socket-dir (when-not windows?
                        (.mkdtemp fs/promises (path/join (os/tmpdir) "majj-editor-")))
           socket-path (if windows?
                         (str "\\\\.\\pipe\\majj-editor-" (crypto/randomUUID))
                         (path/join socket-dir "socket"))
           cancelled? (atom false)
           ^js server (serve editor allow-empty? cancelled?)]
     (-> (p/let [_ (p/create (fn [resolve reject]
                               (-> server
                                   (.once "error" reject)
                                   (.listen socket-path resolve))))
                 draft (jj/config-get cwd "templates.draft_commit_description")
                 editor-command [js/process.execPath (path/join js/__dirname "editorHelper.js")]
                 _ (jj/run-jj cwd (description/editor-args args editor-command draft)
                              {:env {"ELECTRON_RUN_AS_NODE" "1"
                                     "MAJJ_EDITOR_SOCKET" socket-path}
                               :global-args global-args})]
           true)
         (p/catch (fn [e]
                    (if @cancelled?
                      false
                      (throw e))))
         (async/finally (fn []
                          (.close server)
                          (when socket-dir
                            (.rm fs/promises socket-dir #js {:force true :recursive true}))))))))

(defn finish!
  "Saves and closes the active description, letting jj use it."
  []
  (when-let [^js editor (.-activeTextEditor vscode/window)]
    (p/do
      (.save (.-document editor))
      (.executeCommand vscode/commands "workbench.action.closeActiveEditor"))))

(defn cancel!
  "Closes the active description without saving it, making jj abort."
  [{:keys [sessions]}]
  (when-let [uri (some-> (.-activeTextEditor vscode/window) .-document .-uri)]
    (when-let [resolve (get @sessions (.toString uri))]
      (resolve false))
    (.executeCommand vscode/commands "workbench.action.revertAndCloseActiveEditor")))

(defn dispose! [{:keys [sessions tab-listener]}]
  (.dispose ^js tab-listener)
  (doseq [resolve (vals @sessions)]
    (resolve false)))
