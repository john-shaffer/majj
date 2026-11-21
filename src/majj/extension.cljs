(ns majj.extension
  (:require
   ["fs" :as fs]
   ["path" :as path]
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.change-view :as change-view]
   [majj.command-menu :as command-menu]
   [majj.decorations :as decorations]
   [majj.description-editor :as description-editor]
   [majj.diff :as diff]
   [majj.error :as error]
   [majj.help-view :as help-view]
   [majj.jj :as jj]
   [majj.menus :as menus]
   [majj.new-menu :as new-menu]
   [majj.prompt :as prompt]
   [majj.status-view :as status-view]
   [majj.view :as view]
   [promesa.core :as p]))

;; Open views by URI string.
(defonce ^:private views (atom {}))

(defn- view-for [^js uri]
  (get @views (.toString uri)))

(defn- show-error [e]
  (.showErrorMessage vscode/window (str "majj: " (error/message e)))
  nil)

(defn- status-message [message]
  (.setStatusBarMessage vscode/window message 4000))

(defn- other-column
  "The editor group to open views and files in, other than the active one:
  the first group, or the second if the first is active. With only one
  group, this splits the editor."
  []
  (if (> (.. vscode/window -tabGroups -activeTabGroup -viewColumn) (.-One vscode/ViewColumn))
    (.-One vscode/ViewColumn)
    (.-Two vscode/ViewColumn)))

(defn- column-of
  "The editor group with a tab for `uri`, if any."
  [^js uri]
  (some (fn [^js group]
          (when (some (fn [^js tab]
                        (and (instance? vscode/TabInputText (.-input tab))
                             (= (.toString uri) (.toString (.. tab -input -uri)))))
                      (.-tabs group))
            (.-viewColumn group)))
        (.. vscode/window -tabGroups -all)))

(defn- not-found? [e]
  (contains? #{"ENOENT" "ENOTDIR"} (some-> e .-code)))

(defn- working-copy-path
  "The full path of a working copy file to read or write its lines. Refuses
  a path that is or goes through a symlink, which could point outside the
  workspace."
  [root rel-path]
  (letfn [(check [current [part & more]]
            (if (nil? part)
              (path/join root rel-path)
              (let [current (path/join current part)]
                (-> (.lstat fs/promises current)
                    (p/then (fn [^js stats]
                              (if (.isSymbolicLink stats)
                                (throw (js/Error. (str rel-path " is a symlink or inside one")))
                                (check current more))))
                    (p/catch (fn [e]
                               (if (not-found? e)
                                 (path/join root rel-path)
                                 (throw e))))))))]
    (check root (str/split rel-path #"[\\/]"))))

(defn- read-working-copy-file [root rel-path]
  (-> (p/let [full-path (working-copy-path root rel-path)]
        (.readFile fs/promises full-path "utf8"))
      (p/catch (fn [e]
                 (if (not-found? e) "" (throw e))))))

(defn- diff-paths
  "Both paths of a renamed or copied file, or else its one path."
  [{:keys [from path]}]
  (if from [from path] [path]))

(defn- resolve-root
  "The jj workspace of the active editor, or else of the first workspace
  folder that is in one. If there is none, the directory to explain that
  for: the workspace folder of the active file, the file's directory, or else
  the first workspace folder."
  []
  (let [^js active (some-> (.-activeTextEditor vscode/window) .-document .-uri)]
    (if (= view/scheme (some-> active .-scheme))
      (p/resolved (.-query active))
      (let [candidates (into (if (= "file" (some-> active .-scheme))
                               [(path/dirname (.-fsPath active))]
                               [])
                             (keep #(when (= "file" (.. ^js % -uri -scheme)) (.. ^js % -uri -fsPath)))
                             (or (.-workspaceFolders vscode/workspace) []))
            fallback (fn []
                       (let [^js folder (when active (.getWorkspaceFolder vscode/workspace active))]
                         (if (= "file" (some-> folder .-uri .-scheme))
                           (.. folder -uri -fsPath)
                           (do (when (empty? candidates)
                                 (show-error "open a file or folder to show its jj status"))
                               (first candidates)))))]
        (letfn [(try-from [[dir & more]]
                  (if (nil? dir)
                    (fallback)
                    (p/catch (jj/find-root dir) (fn [_] (try-from more)))))]
          (try-from candidates))))))

(defn- show-view
  ([uri preview?] (show-view uri preview? (other-column) false))
  ([uri preview? view-column preserve-focus?]
   (p/let [^js doc (.openTextDocument vscode/workspace uri)
           doc (if (= "majj" (.-languageId doc))
                 doc
                 (.setTextDocumentLanguage vscode/languages doc "majj"))]
     (.showTextDocument vscode/window doc #js {:preserveFocus preserve-focus?
                                               :preview preview?
                                               :viewColumn view-column}))))

(defn- active-editor-view
  "The active editor and its view, if it has one of `kinds`."
  [& kinds]
  (let [^js editor (.-activeTextEditor vscode/window)
        view (some-> editor .-document .-uri view-for)]
    (when (and view (or (empty? kinds) (some #{(:kind view)} kinds)))
      [editor view])))

(defn- view-command
  "A command on the view in the active editor, if it has one of `kinds`,
  `(run view editor)`. The view is refreshed after it unless it resolves to
  false, and errors are shown to the user."
  [kinds run]
  (fn []
    (when-let [[editor view] (apply active-editor-view kinds)]
      (-> (p/let [result (run view editor)]
            (when (not= false result)
              (view/refresh view)))
          (p/catch show-error)))))

(defn- status-command
  "A command on the status view in the active editor (see view-command)."
  [run]
  (view-command [:status] run))

(defn- change-command
  "A command on the change at point in the status view, or on the change a
  change view shows (see view-command)."
  [run]
  (view-command [:change :status] run))

(defn- show-jj-help [root command]
  (show-view (help-view/jj-help-uri-for root command) true (other-column) true))

(defn- plain-command
  "A change command for `(run view editor opts)`, the options that its menu
  sets, that runs it with none."
  [run]
  (change-command #(run %1 %2 {})))

(defn- menu-command
  "A change command that shows the menu of the command with `key` (see
  majj.menus/command-menus), then runs `(run view editor opts)` with the
  options set there."
  [key run]
  (change-command
    (fn [{:keys [root] :as view} editor]
      (p/let [options (command-menu/command-menu
                        key #(show-jj-help root (:command (menus/command-menus key))))]
        (if options
          (run view editor {:global-args (menus/global-args options)})
          false)))))

(defn- line-at-point [^js editor]
  (.. editor -selection -active -line))

(defn- change-view? [view]
  (= :change (:kind view)))

(defn- change-at-point
  "The change on the line at point, if any. Every line of a change view is
  on the change it shows."
  [view editor]
  (if (change-view? view)
    (change-view/change view)
    (status-view/change-at view (line-at-point editor))))

(defn- build-selected-changes
  "The selected working copy changes for a jj command (see
  majj.jj-args/selection-args), or nil if there are none, as in a change
  view. :keep commits to the selected lines, and :discard to discarding
  them."
  ([view] (build-selected-changes view :keep))
  ([{:keys [root] :as view} mode]
   (let [items (when-not (change-view? view) (status-view/selected-files view))]
     (when (seq items)
       (p/let [partial-files
               (p/all (for [{:keys [file-diff selected unselected wc-file]} items
                            :let [to-discard (if (= :keep mode) unselected selected)]
                            ;; A symlink's only "lines" are its target, so it
                            ;; goes in whole.
                            :when (and file-diff to-discard (not (:symlink? file-diff)))]
                        (p/let [current (read-working-copy-file root (:path wc-file))]
                          [(:path wc-file) (diff/discard-lines current file-diff to-discard)])))]
         {:partial-files (into {} partial-files)
          :paths (vec (mapcat (comp :restore-paths :wc-file) items))})))))

(defn- discard-lines!
  "Discards the changed lines in `by-file` (see
  majj.status/discarded-lines-in) from the working copy."
  [{:keys [root] :as view} by-file]
  (p/doseq [[rel-path chunks] by-file]
    (let [file-diff (status-view/diff-for view rel-path)]
      (if (:symlink? file-diff)
        (jj/restore root (diff-paths file-diff))
        (p/let [full-path (working-copy-path root rel-path)
                current (read-working-copy-file root rel-path)]
          (.mkdir fs/promises (path/dirname full-path) #js {:recursive true})
          (.writeFile fs/promises full-path (diff/discard-lines current file-diff chunks)))))))

(defn- discard-selection
  "A selection (see majj.jj-args/selection-args) of the working copy
  `files` (see majj.working-copy) and the changed lines in `by-file` (see
  majj.status/discarded-lines-in) for restoring them."
  [{:keys [root] :as view} files by-file]
  (p/let [partial-files (p/all (for [[rel-path chunks] by-file
                                     :let [file-diff (status-view/diff-for view rel-path)]
                                     :when (not (:symlink? file-diff))]
                                 (p/let [current (read-working-copy-file root rel-path)]
                                   [rel-path (diff/discard-lines current file-diff chunks)])))]
    {:partial-files (into {} partial-files)
     :paths (vec (concat (mapcat :restore-paths files)
                         (mapcat (fn [[rel-path _]]
                                   (let [file-diff (status-view/diff-for view rel-path)]
                                     (if (:symlink? file-diff)
                                       (diff-paths file-diff)
                                       [rel-path])))
                                 by-file)))}))

(defn- discarded-in
  "The working copy files on lines :start to :end, and the changed lines
  there in other files, as :files and :by-file (see
  majj.status/discarded-lines-in). A change view has neither."
  [view {:keys [end start]}]
  (when-not (change-view? view)
    (let [files (status-view/files-in view start end)]
      {:by-file (apply dissoc (status-view/discarded-lines-in view start end) (map :path files))
       :files files})))

(defn- changes-in
  "The changes on lines :start to :end, or the change a change view shows."
  [view {:keys [end start]}]
  (if (change-view? view)
    [(change-view/change view)]
    (status-view/changes-in view start end)))

(defn- selection-lines [^js editor]
  (let [selection (.-selection editor)]
    {:active (.. selection -active -line)
     :empty? (.-isEmpty selection)
     :end (.. selection -end -line)
     :start (.. selection -start -line)}))

(defn activate [^js context]
  (let [decorator (decorations/decorator)
        description-editor (description-editor/create)
        changed (vscode/EventEmitter.)
        editors-for (fn [view]
                      (filter #(= (view/uri-string view) (.toString (.. ^js % -document -uri)))
                              (.-visibleTextEditors vscode/window)))
        ;; Each editor's last selection, to tell double-clicks from other
        ;; mouse selections.
        last-selections (js/WeakMap.)
        get-view (fn [^js uri]
                   (or (view-for uri)
                       (let [notify #(.fire changed (:uri %))
                             path (.-path uri)
                             view (condp = path
                                    change-view/path (view/create :change uri notify)
                                    help-view/help-path (help-view/create-help uri notify context)
                                    help-view/jj-help-path (view/create :jj-help uri notify)
                                    (view/create :status uri notify))]
                         (swap! views assoc (.toString uri) view)
                         view)))
        provider #js {:onDidChange (.-event changed)
                      :provideTextDocumentContent
                      (fn [uri]
                        ;; Views are created lazily here so that status tabs
                        ;; restored on startup work too.
                        (let [view (get-view uri)]
                          (p/let [_ (when-not (view/loaded? view) (view/refresh view))]
                            (str/join "\n" (:lines (view/content view))))))}
        show-status (fn []
                      (p/let [root (resolve-root)]
                        (when root
                          (let [uri (status-view/uri-for root)
                                existing (view-for uri)]
                            (p/do
                              (show-view uri false (or (column-of uri) (other-column)) false)
                              ;; Like magit, invoking status on an already open
                              ;; view refreshes it.
                              (when (some-> existing view/loaded?)
                                (view/refresh existing)))))))
        ;; Like magit's revision buffer, change views open as a preview so
        ;; that visiting another change replaces the tab rather than piling
        ;; them up.
        visit (fn []
                (when-let [[editor view] (active-editor-view :change :status)]
                  (let [line (line-at-point editor)
                        root (:root view)
                        location (if (= :status (:kind view))
                                   (status-view/location-at view line)
                                   (change-view/location-at view line))]
                    (if location
                      ;; A diff line opens its file at that line, or for an
                      ;; older change, where that line is now.
                      (let [uri (.file vscode/Uri (path/join root (:path location)))]
                        (-> (p/let [_ (.stat fs/promises (.-fsPath uri))
                                    line (if (= :change (:kind view))
                                           (jj/working-copy-line root (change-view/change view)
                                                                 (:path location) (:line location))
                                           (:line location))
                                    position (vscode/Position. (dec line) 0)]
                              (.showTextDocument vscode/window uri
                                                 #js {:selection (vscode/Range. position position)
                                                      :viewColumn (other-column)}))
                            (p/catch (fn [_]
                                       (status-message (str (:path location)
                                                            " isn't in the working copy"))
                                       nil))))
                      (when (= :status (:kind view))
                        (let [file (status-view/file-at view line)
                              change (status-view/change-at view line)]
                          (cond
                            (and file (not (:deleted? file)))
                            (.showTextDocument vscode/window
                                               (.file vscode/Uri (path/join root (:path file)))
                                               #js {:viewColumn (other-column)})

                            change (show-view (change-view/uri-for root change) true))))))))
        abandon-change (status-command
                         (fn [view editor]
                           (let [changes (changes-in view (selection-lines editor))]
                             (if (seq changes)
                               (jj/abandon (:root view) changes)
                               false))))
        absorb-at-point (fn [view editor opts]
                          (jj/absorb (:root view) (or (change-at-point view editor) "@") opts))
        bookmark-at-point (change-command
                            (fn [view editor]
                              (let [revision (or (change-at-point view editor) "@")]
                                (p/let [name (prompt/prompt-input (str "Set bookmark on " revision))]
                                  (if (seq name)
                                    (jj/bookmark-set (:root view) name revision)
                                    false)))))
        commit-working-copy (status-command
                              (fn [{:keys [root] :as view} _]
                                (p/let [selection (build-selected-changes view)
                                        desc (jj/description root "@")
                                        committed? (if (str/blank? desc)
                                                     (jj/with-selection
                                                       selection
                                                       #(description-editor/run-with-editor
                                                          description-editor root (into ["commit"] %)))
                                                     (p/do (jj/commit root selection) true))]
                                  (if committed?
                                    (status-view/clear-selection! view)
                                    (do (status-message "Commit canceled.")
                                        false)))))
        describe-at-point (fn [view editor opts]
                            (let [revision (or (change-at-point view editor) "@")]
                              ;; Unlike for a commit, clearing a description on
                              ;; purpose is a reasonable edit.
                              (p/let [described? (description-editor/run-with-editor
                                                   description-editor (:root view)
                                                   ["describe" revision] (assoc opts :allow-empty? true))]
                                (when-not described?
                                  (status-message "Describe canceled.")
                                  false))))
        ;; Discards the working copy changes at point or in the selection, or
        ;; else abandons the changes there. jj undo can reverse either, so
        ;; unlike with git there's no confirmation.
        discard (fn [{:keys [root] :as view} editor opts]
                  (let [lines (selection-lines editor)
                        {:keys [by-file files]} (discarded-in view lines)
                        changes (changes-in view lines)]
                    (cond
                      (seq files) (p/let [selection (discard-selection view files by-file)]
                                    (jj/restore-changes root selection opts))
                      ;; Snapshots on both sides make the edit its own jj
                      ;; operation, which jj undo can undo.
                      (seq by-file) (p/do
                                      (jj/snapshot root)
                                      (discard-lines! view by-file)
                                      (jj/snapshot root))
                      (seq changes) (jj/abandon root changes opts)
                      :else false)))
        edit-change (fn [view editor opts]
                      (if-let [change (change-at-point view editor)]
                        (jj/edit (:root view) change opts)
                        false))
        split-selected (status-command
                         (fn [view _]
                           (p/let [selection (build-selected-changes view)]
                             (if selection
                               (p/do (jj/split (:root view) selection)
                                     (status-view/clear-selection! view))
                               false))))
        squash-selected (fn [{:keys [root] :as view} editor opts]
                          ;; Into the change at point, unless that's the
                          ;; working copy itself.
                          (let [change (change-at-point view editor)]
                            (p/let [[working-copy] (if change (jj/entry-ids root "@") [])
                                    selection (build-selected-changes view)]
                              (jj/squash root selection (when (not= change working-copy) change) opts)
                              (status-view/clear-selection! view))))
        new-on-change (change-command
                        (fn [view editor]
                          (jj/new-change (:root view) (or (change-at-point view editor) "@"))))
        new-with-arguments (change-command
                             (fn [{:keys [root] :as view} editor]
                               (let [change (change-at-point view editor)
                                     parent (if change
                                              {:label (subs change 0 (min 8 (count change))) :revset change}
                                              {:label "@" :revset "@"})]
                                 (p/let [args (new-menu/new-menu root parent #(show-jj-help root "new"))]
                                   (if args
                                     (jj/run-jj root args)
                                     false)))))
        ;; Shows the parent or child of the change in a change view, if it has
        ;; just one (other than the root), replacing the view's preview tab.
        show-neighbor (fn [{:keys [root] :as view} direction]
                        (let [change (change-view/change view)
                              revset (if (= :parent direction)
                                       (str change "- ~ root()")
                                       (str change "+"))]
                          (-> (p/let [[neighbor & others] (jj/entry-ids root revset)]
                                (if (and neighbor (empty? others))
                                  (show-view (change-view/uri-for root neighbor) true
                                             (or (column-of (:uri view)) (other-column)) false)
                                  (status-message
                                    (str (subs change 0 (min 8 (count change))) " has "
                                         (+ (count others) (if neighbor 1 0)) " "
                                         (if (= :parent direction) "parents" "children")))))
                              (p/catch show-error))))
        ;; In a change view, shows the next change; elsewhere, moves the
        ;; working copy to it (`jj next`).
        move-to-next (fn []
                       (if-let [[_ view] (active-editor-view :change)]
                         (show-neighbor view :child)
                         ((status-command (fn [view _] (jj/next-change (:root view)))))))
        ;; In a change view, shows the previous change; elsewhere, moves the
        ;; working copy to it (`jj prev`).
        move-to-prev (fn []
                       (if-let [[_ view] (active-editor-view :change)]
                         (show-neighbor view :parent)
                         ((status-command (fn [view _] (jj/prev-change (:root view)))))))
        rebase-change (fn [view editor opts]
                        (let [source (or (change-at-point view editor) "@")]
                          (p/let [dest (prompt/prompt-input (str "Rebase " source " onto"))]
                            (if (seq dest)
                              (jj/rebase (:root view) source dest opts)
                              false))))
        restore-at-point (fn [{:keys [root] :as view} editor opts]
                           (p/let [selected (build-selected-changes view :discard)]
                             (if selected
                               (p/do (jj/restore-changes root selected opts)
                                     (status-view/clear-selection! view))
                               (let [{:keys [by-file files]} (discarded-in view (selection-lines editor))]
                                 (if (or (seq files) (seq by-file))
                                   (p/let [selection (discard-selection view files by-file)]
                                     (jj/restore-changes root selection opts))
                                   (jj/restore-revision root (or (change-at-point view editor) "@") opts))))))
        show-help (fn []
                    (let [^js active (some-> (.-activeTextEditor vscode/window) .-document .-uri)]
                      (p/let [root (if (= view/scheme (some-> active .-scheme))
                                     (.-query active)
                                     (p/then (resolve-root) #(or % "")))
                              uri (help-view/help-uri-for root)
                              existing (view-for uri)]
                        (show-view uri true)
                        (when (some-> existing view/loaded?)
                          (view/refresh existing)))))
        refresh (fn []
                  (some-> (active-editor-view) second view/refresh))
        toggle-fold (fn []
                      (when-let [[^js editor view] (active-editor-view)]
                        (let [line (line-at-point editor)
                              header-line (view/toggle-fold view line)]
                          (when (and header-line (> line header-line))
                            (set! (.-selection editor) (vscode/Selection. header-line 0 header-line 0))))))
        toggle-select (fn []
                        (when-let [[^js editor view] (active-editor-view :status)]
                          (status-view/toggle-select! view
                                                      (.. editor -selection -start -line)
                                                      (.. editor -selection -end -line))))
        run-on-view (fn [command]
                      (fn []
                        (when-let [[_ view] (active-editor-view)]
                          (-> (p/do (command (:root view))
                                    (view/refresh view))
                              (p/catch show-error)))))
        commands {"majj.abandon" abandon-change
                  "majj.absorb" (plain-command absorb-at-point)
                  "majj.absorbMenu" (menu-command "a" absorb-at-point)
                  "majj.bookmark" bookmark-at-point
                  "majj.cancelEditing" #(description-editor/cancel! description-editor)
                  "majj.commit" commit-working-copy
                  "majj.describe" (plain-command describe-at-point)
                  "majj.describeMenu" (menu-command "d" describe-at-point)
                  "majj.discard" (plain-command discard)
                  "majj.discardMenu" (menu-command "k" discard)
                  "majj.edit" (plain-command edit-change)
                  "majj.editMenu" (menu-command "e" edit-change)
                  "majj.finishEditing" description-editor/finish!
                  "majj.help" show-help
                  "majj.new" new-on-change
                  "majj.newMenu" new-with-arguments
                  "majj.next" move-to-next
                  "majj.prev" move-to-prev
                  "majj.rebase" (plain-command rebase-change)
                  "majj.rebaseMenu" (menu-command "r" rebase-change)
                  "majj.redo" (run-on-view jj/redo)
                  "majj.refresh" refresh
                  "majj.restore" (plain-command restore-at-point)
                  "majj.restoreMenu" (menu-command "X" restore-at-point)
                  "majj.split" split-selected
                  "majj.squash" (plain-command squash-selected)
                  "majj.squashMenu" (menu-command "S" squash-selected)
                  "majj.status" show-status
                  "majj.toggleFold" toggle-fold
                  "majj.toggleSelect" toggle-select
                  "majj.undo" (run-on-view jj/undo)
                  "majj.visit" visit}
        subscriptions
        (concat
          [#js {:dispose #(decorations/dispose! decorator)}
           #js {:dispose #(description-editor/dispose! description-editor)}
           changed
           (.registerTextDocumentContentProvider vscode/workspace view/scheme provider)]
          (for [[command f] commands]
            (.registerCommand vscode/commands command f))
          [;; VS Code has no double-click event, but a double-click selects the
           ;; word under the mouse, right after its first click put the cursor
           ;; in that word. A drag or shift+click that covers a word doesn't
           ;; start from a cursor in it.
           (.onDidChangeTextEditorSelection
             vscode/window
             (fn [^js e]
               (let [^js editor (.-textEditor e)
                     selections (.-selections e)
                     ^js previous (.get last-selections editor)
                     ^js selection (aget selections 0)
                     view (view-for (.. editor -document -uri))]
                 (.set last-selections editor selection)
                 (when (and (= (.-kind e) (.-Mouse vscode/TextEditorSelectionChangeKind))
                            (= 1 (.-length selections))
                            (not (.-isEmpty selection))
                            (some-> previous .-isEmpty)
                            (#{:change :status} (:kind view)))
                   (let [^js word (.getWordRangeAtPosition (.-document editor) (.-start selection))]
                     (when (and word (.isEqual word selection) (.contains word (.-active previous)))
                       (set! (.-selection editor) (vscode/Selection. (.-start selection) (.-start selection)))
                       (visit)))))))
           (.onDidChangeTextDocument
             vscode/workspace
             (fn [^js e]
               (when-let [view (view-for (.. e -document -uri))]
                 (doseq [editor (editors-for view)]
                   (decorations/apply! decorator editor (view/content view))))))
           (.onDidChangeVisibleTextEditors
             vscode/window
             (fn [editors]
               (doseq [^js editor editors]
                 (when-let [view (view-for (.. editor -document -uri))]
                   (decorations/apply! decorator editor (view/content view))
                   (view/on-did-become-visible view)))))
           (.onDidCloseTextDocument
             vscode/workspace
             (fn [^js doc]
               (when-let [view (view-for (.-uri doc))]
                 (view/dispose! view))
               (swap! views dissoc (.toString (.-uri doc)))))
           (.onDidChangeConfiguration
             vscode/workspace
             (fn [^js e]
               (when (.affectsConfiguration e "majj")
                 (doseq [view (vals @views)]
                   (view/configure view)
                   (view/request-refresh view)))))
           #js {:dispose (fn []
                           (doseq [view (vals @views)]
                             (view/dispose! view)))}])]
    (doseq [subscription subscriptions]
      (.push (.-subscriptions context) subscription))
    #js {;; Sends keyboard input to the open input prompt. Used by tests.
         :answerConfirmation (fn [input]
                               (some-> (prompt/active-prompt) :answer (apply [input]))
                               nil)
         ;; The text of the open input prompt, if any. Used by tests.
         :confirmPrompt #(or (:title (prompt/active-prompt)) js/undefined)
         ;; The rendered status for a workspace root, if a status view for it
         ;; is open. Used by tests.
         :getStatus #(or (some-> (view-for (status-view/uri-for %)) view/content clj->js)
                         js/undefined)}))

(defn deactivate [])
