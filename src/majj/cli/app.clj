(ns majj.cli.app
  "The interactive status, change, and help views.

  The app is a map of :root, the workspace, :terminal, :views, a stack of
  views whose last is shown, and what's shown below the view: a :message,
  a :prompt for a line of input, the open :menu, or the :prefix key typed so
  far. The :menu is a map of the :key of its command, its :options, and the
  index of the entry at its :cursor, if it's been moved. A command run from
  a menu has its :global-args (see majj.menus) while its prompt is open.

  A view is a map of :kind (:change, :help, or :status), its styled :text,
  the :cursor line, and the :top line shown, plus what each kind keeps: see
  majj.status-view and majj.change-view in the extension, whose state the
  views mirror."
  (:require
   [clojure.string :as str]
   [majj.ansi :as ansi]
   [majj.cli.editor :as editor]
   [majj.cli.jj :as jj]
   [majj.cli.render :as render]
   [majj.cli.status :as cli-status]
   [majj.cli.terminal :as terminal]
   [majj.cli.working-copy :as working-copy]
   [majj.diff :as diff]
   [majj.error :as error]
   [majj.help :as help]
   [majj.jj-args :as jj-args]
   [majj.menus :as menus]
   [majj.new-options :as new-options]
   [majj.status :as status]
   [majj.util :as util]))

;;; Views

(defn- top-view [app]
  (peek (:views app)))

(defn- update-top [app f & args]
  (update app :views #(conj (pop %) (apply f (peek %) args))))

(defn- clamp-cursor [view]
  (let [n (count (get-in view [:text :lines]))]
    (update view :cursor #(max 0 (min (or % 0) (dec n))))))

(defmulti ^:private render-view
  "The view with its :text freshly rendered from jj."
  (fn [_root view] (:kind view)))

(defn- format-status [view]
  (let [formatted (status/format-status (:raw view) (:state view))]
    (assoc view :status formatted :text (:text formatted))))

(defmethod render-view :status [root view]
  (try
    (let [raw (cli-status/fetch-status-data root (:expanded-elisions view))]
      (format-status (-> view
                         (assoc :raw raw)
                         (update :state status/prune raw))))
    (catch Exception e
      (let [formatted (status/error-status root e)]
        (assoc view :raw nil :status formatted :text (:text formatted))))))

(defn- format-show [view]
  (let [text (ansi/build (diff/append-show ansi/builder (:raw-show view)
                                           (select-keys view [:collapsed-chunks :collapsed-files])))]
    (assoc view
           :show (select-keys text [:diff-lines :file-lines :fold-spans])
           :text (select-keys text [:lines :spans]))))

(defmethod render-view :change [root view]
  (try
    (format-show (assoc view :raw-show (jj/run-jj root ["show" "--git" (:change view)] {:color? true})))
    (catch Exception e
      (assoc view :raw-show nil :show {} :text (ansi/build (error/append-error ansi/builder e))))))

(defmethod render-view :jj-help [root view]
  (try
    (assoc view :text (ansi/build (ansi/append-ansi ansi/builder
                                                    (jj/run-jj root ["help" (:command view)] {:color? true}))))
    (catch Exception e
      (assoc view :text (ansi/build (error/append-error ansi/builder e))))))

(def ^:private keymap
  "The keys of commands that majj.help describes, as it expects them."
  [{:command "majj.absorb" :key "a"}
   {:command "majj.bookmark" :key "b"}
   {:command "majj.commit" :key "c"}
   {:command "majj.describe" :key "d"}
   {:command "majj.discard" :key "k"}
   {:command "majj.edit" :key "e"}
   {:command "majj.new" :key "n"}
   {:command "majj.newMenu" :key "- n"}
   {:command "majj.rebase" :key "r"}
   {:command "majj.redo" :key "ctrl+y"}
   {:command "majj.refresh" :key "g"}
   {:command "majj.restore" :key "X"}
   {:command "majj.split" :key "s"}
   {:command "majj.squash" :key "S"}
   {:command "majj.toggleFold" :key "tab"}
   {:command "majj.toggleSelect" :key "space"}
   {:command "majj.undo" :key "ctrl+z"}
   {:command "majj.visit" :key "enter"}
   {:command "workbench.action.closeActiveEditor" :key "q"}])

(def ^:private movement
  [["↑ ↓" "move up or down (also ctrl+p, ctrl+n)"]
   ["[ ]" "move to the previous or next change, file, or chunk"]
   ["PgUp PgDn" "move up or down a page (also alt+v, ctrl+v)"]
   ["Home End" "move to the top or bottom (also alt+<, alt+>)"]
   ["ctrl+s" "move to the next line containing some text"]])

(defmethod render-view :help [_ view]
  (assoc view :text (ansi/build
                      (reduce (fn [b [k description]]
                                (-> b
                                    (ansi/append "  ")
                                    (ansi/append k {:fg {:kind :ansi :index 4}})
                                    (ansi/append (str/join (repeat (- 12 (count k)) " ")))
                                    (ansi/append description)
                                    ansi/newline*))
                              (-> (merge ansi/builder (help/render-help keymap))
                                  ansi/separate
                                  (ansi/append "Movement" {:bold true})
                                  ansi/newline*)
                              movement))))

(defn- refresh
  "The app with its shown view rendered again."
  [{:keys [root] :as app}]
  (update-top app #(clamp-cursor (render-view root %))))

(defn- push-view [app view]
  (refresh (update app :views conj (merge {:cursor 0 :top 0} view))))

;;; What's at point

(defn- cursor [app]
  (:cursor (top-view app)))

(defn- status-at [app k]
  (get-in (top-view app) [:status k (cursor app)]))

(defn- change-at-point
  "The change on the cursor's line, if any. Every line of the change view is
  on the change it shows."
  [app]
  (let [{:keys [change kind]} (top-view app)]
    (case kind
      :change change
      :status (status-at app :changes)
      nil)))

(defn- discarded-at-point
  "The changed lines on the cursor's line (see
  majj.status/discarded-lines-in). The change view has none."
  [app]
  (let [{:keys [cursor kind status]} (top-view app)]
    (when (= :status kind)
      (status/discarded-lines-in status cursor cursor))))

(defn- points
  "The lines that `[` and `]` move between: the first line of each change,
  and the header of each file and chunk."
  [{:keys [kind] :as view}]
  (let [fold-headers (fn [spans] (map :header-line (vals spans)))]
    (into (sorted-set)
          (case kind
            :status (let [{:keys [changes elisions files fold-spans]} (:status view)]
                      (concat (keep (fn [[line change]]
                                      (when (not= change (get changes (dec line))) line))
                                    changes)
                              (keys elisions)
                              (keys files)
                              (fold-headers fold-spans)))
            :change (let [{:keys [file-lines fold-spans]} (:show view)]
                      (concat (keys file-lines) (fold-headers fold-spans)))
            []))))

;;; Moving

(defn- move-to [app line]
  (update-top app #(clamp-cursor (assoc % :cursor line))))

(defn- move-by [app n]
  (move-to app (+ (cursor app) n)))

(defn- page-height [app]
  (max 1 (- (first (:size app)) 2)))

(defn- search
  "Moves to the next line after the cursor that contains `text`, wrapping
  around to the top."
  [app text]
  (let [lines (get-in (top-view app) [:text :lines])
        n (count lines)
        line (->> (range 1 (inc n))
                  (map #(mod (+ (cursor app) %) n))
                  (filter #(str/includes? (get lines %) text))
                  first)]
    (if line
      (move-to app line)
      (assoc app :message (str "No line contains " text)))))

(defn- move-to-point [app direction]
  (let [ps (points (top-view app))
        line (if (= :next direction)
               (first (subseq ps > (cursor app)))
               (first (rsubseq ps < (cursor app))))]
    (if line (move-to app line) app)))

;;; Running commands

(defn- message [app text]
  (assoc app :message text))

(defn- run-command
  "Calls `(f app)`, which runs jj with the app's :global-args, and refreshes
  the view after it unless it returns false. A string result is shown as a
  message, and a function result is applied to the app first. Errors are
  shown too."
  [app f]
  (try
    (let [result (binding [jj/*global-args* (:global-args app [])]
                   (f app))]
      (cond
        (false? result) app
        (string? result) (message (refresh app) result)
        (fn? result) (refresh (result app))
        :else (refresh app)))
    (catch Exception e
      (message (refresh app) (str "majj: " (error/message e))))))

(defn- with-editor
  "Calls `f` with the terminal given back for an editor."
  [app f]
  (terminal/with-suspended (:terminal app) f))

(defn- prompt
  "Asks for a line of input with `label`, then calls `(on-submit app text)`."
  [app label on-submit]
  (assoc app :prompt {:label label :on-submit on-submit :text ""}))

(defn- selection
  "The selected working copy changes (see majj.cli.working-copy/selection),
  or nil if there are none, as in the change view."
  [{:keys [root] :as app} mode]
  (let [view (top-view app)]
    (when (= :status (:kind view))
      (working-copy/selection root (:status view) (get-in view [:state :selected]) mode))))

(defn- clear-selection [app]
  (update-top app assoc-in [:state :selected] {}))

(defn- view-command
  "A command that runs `(f app root)` in a view of one of `kinds`."
  [kinds f]
  (fn [app]
    (if (contains? kinds (:kind (top-view app)))
      (run-command app #(f % (:root %)))
      app)))

(defn- status-command
  "A command that runs `(f app root)` in the status view."
  [f]
  (view-command #{:status} f))

(def ^:private change-views
  "The kinds of view with a change at point."
  #{:change :status})

(defn- change-command
  "A command that runs `(f app root)` on the change at point in the status
  view, or on the change the change view shows."
  [f]
  (view-command change-views f))

(defn- open-file
  "Opens the working copy file at `rel-path` at `line` in the editor."
  [{:keys [root] :as app} rel-path line]
  (let [file (java.io.File. ^String root ^String rel-path)]
    (if (.exists file)
      (try
        (let [ed (editor/resolve-editor root)]
          (with-editor app #(editor/run-editor ed (str file) line))
          (refresh app))
        (catch Exception e
          (message app (str "majj: " (error/message e)))))
      (message app (str rel-path " isn't in the working copy")))))

(defn- visit
  "Opens the file or change at point."
  [app]
  (let [{:keys [kind] :as view} (top-view app)
        line (:cursor view)]
    (case kind
      :status (let [{:keys [chunk-index file line-index]} (status-at app :diff-lines)
                    wc-file (status-at app :files)
                    change (status-at app :changes)]
                (cond
                  file (open-file app (:path file) (diff/new-line-number file chunk-index line-index))
                  (and wc-file (not (:deleted? wc-file))) (open-file app (:path wc-file) 1)
                  change (push-view app {:change change :kind :change})
                  :else app))
      :change (let [{:keys [diff-lines file-lines]} (:show view)]
                (if-let [{:keys [chunk-index file line-index]} (get diff-lines line)]
                  (open-file app (:path file)
                             (jj/working-copy-line (:root app) (:change view) (:path file)
                                                   (diff/new-line-number file chunk-index line-index)))
                  (if-let [file (get file-lines line)]
                    (open-file app (:path file) 1)
                    app)))
      app)))

(defn- toggle [s k]
  (if (contains? s k) (disj s k) (conj (or s #{}) k)))

(defn- keep-header
  "The view with the cursor moved to the header of the section it collapsed."
  [view header-line]
  (cond-> view
    (and header-line (> (:cursor view) header-line)) (assoc :cursor header-line)))

(defn- toggle-fold [app]
  (let [{:keys [kind] :as view} (top-view app)
        line (:cursor view)]
    (case kind
      :status (let [elided (status-at app :elisions)
                    revealed-by (status-at app :revealed)
                    {:keys [header-line key] fold-kind :kind} (status-at app :fold-spans)]
                (cond
                  (or elided revealed-by)
                  (refresh (update-top app update :expanded-elisions
                                       #(if elided (conj (or % #{}) elided) (disj % revealed-by))))

                  (and key (:raw view))
                  (update-top app #(-> %
                                       (update-in [:state (if (= :file fold-kind) :expanded-files :collapsed-chunks)]
                                                  toggle key)
                                       format-status
                                       (keep-header header-line)
                                       clamp-cursor))

                  :else app))
      :change (let [{:keys [header-line key] fold-kind :kind} (get-in view [:show :fold-spans line])]
                (if (and key (some? (:raw-show view)))
                  (update-top app #(-> %
                                       (update (if (= :file fold-kind) :collapsed-files :collapsed-chunks) toggle key)
                                       format-show
                                       (keep-header header-line)
                                       clamp-cursor))
                  app))
      app)))

(defn- toggle-select [app]
  (let [view (top-view app)]
    (if (and (= :status (:kind view)) (:raw view))
      (update-top app #(format-status (update-in % [:state :selected] status/toggle-select (:status %)
                                                 (:cursor %) (:cursor %))))
      app)))

(defn- commit [app root]
  (let [sel (selection app :keep)
        committed? (if (str/blank? (jj/run-jj root ["log" "--no-graph" "-r" "@" "-T" "description"]))
                     (with-editor app
                       #(jj/with-selection sel (fn [args] (editor/run-with-editor root (into ["commit"] args)))))
                     (do (jj/with-selection sel #(jj/run-jj root (into ["commit" "--config" "ui.editor=\"true\""] %)))
                         true))]
    (if committed? clear-selection "Commit canceled.")))

(defn- describe [app root]
  ;; Unlike for a commit, clearing a description on purpose is a reasonable
  ;; edit.
  (when-not (with-editor app
              #(editor/run-with-editor root ["describe" (or (change-at-point app) "@")] {:allow-empty? true}))
    "Describe canceled."))

(defn- discard
  "Discards working copy changes at point, or abandons the change at point.
  jj undo can reverse either, so unlike with git there's no confirmation."
  [app root]
  (let [wc-file (status-at app :files)
        view (top-view app)
        by-file (discarded-at-point app)
        restore #(jj/run-jj root (into ["restore" "--"] (map jj-args/fileset) %))]
    (cond
      wc-file (restore (:restore-paths wc-file))
      ;; Snapshots on both sides make the edit its own jj operation, which jj
      ;; undo can undo.
      (seq by-file) (do (jj/run-jj root ["util" "snapshot"])
                        (working-copy/discard-lines! root (:status view) by-file restore)
                        (jj/run-jj root ["util" "snapshot"]))
      (change-at-point app) (jj/run-jj root ["abandon" (change-at-point app)])
      :else false)))

(defn- restore-at-point [app root]
  (let [view (top-view app)
        sel (selection app :discard)
        wc-file (status-at app :files)
        by-file (discarded-at-point app)
        restore-changes (fn [sel] (jj/with-selection sel #(jj/run-jj root (into ["restore"] %))))]
    (cond
      sel (do (restore-changes sel) clear-selection)
      wc-file (jj/run-jj root (into ["restore" "--"] (map jj-args/fileset) (:restore-paths wc-file)))
      (seq by-file) (restore-changes (working-copy/lines-selection root (:status view) by-file))
      :else (jj/run-jj root ["restore" "-c" (or (change-at-point app) "@")]))))

(defn- split [app root]
  (if-let [sel (selection app :keep)]
    (do (jj/with-selection sel #(jj/run-jj root (into ["split" "-m" ""] %)))
        clear-selection)
    false))

(defn- squash
  "Squashes the selected working copy changes (or all of them if none are
  selected) into the change at point, unless that's the working copy itself,
  or else `@-`."
  [app root]
  (let [change (change-at-point app)
        working-copy (when change (first (jj/entry-ids root "@")))
        into-change (when (not= change working-copy) change)]
    (jj/with-selection (selection app :keep)
      #(jj/run-jj root (into (cond-> ["squash" "--config" "ui.editor=\"true\""]
                               into-change (conj "--into" into-change))
                             %)))
    clear-selection))

(defn- prompted-change-command
  "A change command that asks for input with `(label revision)` first, where
  `revision` is the change at point or `@`, then runs `(f root revision
  input)` unless the input is empty."
  [label f]
  (fn [app]
    (if (change-views (:kind (top-view app)))
      (let [revision (or (change-at-point app) "@")]
        (prompt app (label revision)
                (fn [app input]
                  (if (str/blank? input)
                    app
                    (run-command app (fn [{:keys [root]}] (f root revision input)))))))
      app)))

;;; The jj new menu

(defn- short-id [change]
  (subs change 0 (min 8 (count change))))

(defn- open-new-menu [app]
  (if (change-views (:kind (top-view app)))
    (let [change (change-at-point app)]
      (assoc app :menu {:key "n"
                        :options (new-options/default-options
                                   (if change
                                     {:label (short-id change) :revset change}
                                     {:label "@" :revset "@"}))}))
    app))

(defn- open-command-menu [key]
  (fn [app]
    (if (change-views (:kind (top-view app)))
      (assoc app :menu {:key key :options {:ignore-immutable? false}})
      app)))

(defn- menu-revision-prompt
  "Asks for a revset to pick for the menu, applying `(f options revision)`."
  [app label f]
  (prompt app label (fn [app input]
                      (if (str/blank? input)
                        app
                        (update-in app [:menu :options] f {:label input :revset (str/trim input)})))))

(defn- shown-menu
  "The open menu's entries (see majj.menus)."
  [app]
  (let [{:keys [key options]} (:menu app)]
    (if (= "n" key)
      (menus/new-menu options)
      (menus/command-menu key options))))

(defn- move-menu-cursor
  "Moves the menu's cursor `n` entries down, wrapping around. Before it's
  been moved, it's just above the first entry and below the last."
  [app n]
  (let [n-entries (count (menus/entries (shown-menu app)))]
    (update-in app [:menu :cursor] #(mod (cond % (+ % n) (pos? n) 0 :else -1) n-entries))))

(declare change-commands)

(defn- choose-command-menu-entry [app id]
  (let [{:keys [key options]} (:menu app)]
    (case id
      :help (push-view app {:command (:command (menus/command-menus key)) :kind :jj-help})
      :ignore-immutable (update-in app [:menu :options :ignore-immutable?] not)
      :run ((change-commands key) (-> app
                                      (dissoc :menu)
                                      (assoc :global-args (menus/global-args options))))
      app)))

(defn- choose-new-menu-entry [app id]
  (let [options (get-in app [:menu :options])]
    (case id
      :after (menu-revision-prompt app "Insert after revset: " #(update %1 :after new-options/toggle-revision %2))
      :before (menu-revision-prompt app "Insert before revset: " #(update %1 :before new-options/toggle-revision %2))
      :edit (update-in app [:menu :options :edit?] not)
      :help (push-view app {:command "new" :kind :jj-help})
      :ignore-immutable (update-in app [:menu :options :ignore-immutable?] not)
      :message (prompt app "Message: " (fn [app input]
                                         (assoc-in app [:menu :options :message] (when-not (str/blank? input) input))))
      :parents (menu-revision-prompt app "Parent revset: " new-options/toggle-parent)
      :run (run-command (dissoc app :menu) #(jj/run-jj (:root %) (new-options/new-args options)))
      app)))

(defn- menu-key [app key]
  (let [menu (shown-menu app)
        cursor (get-in app [:menu :cursor])]
    (case key
      ("escape" "q" "ctrl+g") (dissoc app :menu)
      ("down" "ctrl+n") (move-menu-cursor app 1)
      ("up" "ctrl+p") (move-menu-cursor app -1)
      (let [entry (if (= "enter" key)
                    (when cursor (nth (menus/entries menu) cursor))
                    (menus/entry-for-key menu key))]
        (if (= "n" (get-in app [:menu :key]))
          (choose-new-menu-entry app (:id entry))
          (choose-command-menu-entry app (:id entry)))))))

(defn- menu-lines
  "The lines describing `menu` (see majj.menus), with `>` marking the entry
  at `cursor`, and how to close it."
  [{:keys [sections title] :as menu} cursor]
  (let [entries (menus/entries menu)
        key-width (apply max (map #(count (str/join " " (:keys %))) entries))
        description-width (apply max 0 (map #(count (:description %)) (filter :value entries)))
        line (fn [mark keys text]
               (str/trimr (str mark (util/pad-end (str/join " " keys) key-width) "  " text)))
        entry-line (fn [i {:keys [description keys value]}]
                     (line (if (= i cursor) ">" " ")
                           keys
                           (if value
                             (str (util/pad-end description description-width) "  " value)
                             description)))
        [lines] (reduce (fn [[lines i] {:keys [entries title]}]
                          [(into (conj lines title) (map-indexed #(entry-line (+ i %1) %2)) entries)
                           (+ i (count entries))])
                        [[title] 0]
                        sections)]
    (conj lines (line " " ["q"] "Close"))))

;;; Keys

(def ^:private common-commands
  {"?" #(push-view % {:kind :help})
   "alt+<" #(move-to % 0)
   "alt+>" #(move-to % Integer/MAX_VALUE)
   "alt+v" #(move-by % (- (page-height %)))
   "ctrl+n" #(move-by % 1)
   "ctrl+p" #(move-by % -1)
   "ctrl+s" #(prompt % "Search: " (fn [app text] (if (str/blank? text) app (search app text))))
   "ctrl+v" #(move-by % (page-height %))
   "ctrl+y" #(run-command % (fn [{:keys [root]}] (jj/run-jj root ["redo"])))
   "ctrl+z" #(run-command % (fn [{:keys [root]}] (jj/run-jj root ["undo"])))
   "down" #(move-by % 1)
   "end" #(move-to % Integer/MAX_VALUE)
   "enter" visit
   "g" refresh
   "h" #(push-view % {:kind :help})
   "home" #(move-to % 0)
   "pagedown" #(move-by % (page-height %))
   "pageup" #(move-by % (- (page-height %)))
   "q" #(if (> (count (:views %)) 1)
          (refresh (update % :views pop))
          (assoc % :quit? true))
   "tab" toggle-fold
   "up" #(move-by % -1)
   "[" #(move-to-point % :previous)
   "]" #(move-to-point % :next)})

(def ^:private change-commands
  "The commands on the change at point, in the status and change views."
  {"S" (change-command squash)
   "X" (change-command restore-at-point)
   "a" (change-command (fn [app root] (jj/run-jj root ["absorb" "--from" (or (change-at-point app) "@")])))
   "b" (prompted-change-command #(str "Set bookmark on " % ": ")
                                (fn [root revision name]
                                  (jj/run-jj root ["bookmark" "set" "--allow-backwards" "-r" revision "--" name])))
   "d" (change-command describe)
   "e" (change-command (fn [app root]
                         (if-let [change (change-at-point app)]
                           (jj/run-jj root ["edit" change])
                           false)))
   "k" (change-command discard)
   "n" (change-command (fn [app root] (jj/run-jj root ["new" (or (change-at-point app) "@")])))
   "r" (prompted-change-command #(str "Rebase " % " onto: ")
                                (fn [root source input]
                                  (let [args (jj-args/rebase-args source input)]
                                    (when (seq args) (jj/run-jj root args)))))})

(def ^:private status-commands
  {"c" (status-command commit)
   "s" (status-command split)
   "space" toggle-select})

(def ^:private prefix-commands
  {"-" (into {"n" open-new-menu}
             (map (fn [k] [k (open-command-menu k)]))
             (keys menus/command-menus))})

(defn- prompt-key [app key]
  (let [{:keys [on-submit text]} (:prompt app)
        app' (dissoc app :prompt)]
    (cond
      (#{"escape" "ctrl+g"} key) app'
      (= "enter" key) (on-submit app' text)
      (= "backspace" key) (update-in app [:prompt :text] #(subs % 0 (max 0 (dec (count %)))))
      (= "space" key) (update-in app [:prompt :text] str " ")
      (= 1 (count key)) (update-in app [:prompt :text] str key)
      :else app)))

(defn- handle-key*
  [app key]
  (let [kind (:kind (top-view app))]
    (cond
      (:prompt app) (prompt-key app key)
      (:menu app) (menu-key app key)
      (:prefix app) (let [f (get-in prefix-commands [(:prefix app) key])]
                      (if f
                        (f (dissoc app :prefix))
                        (message (dissoc app :prefix) (str (:prefix app) " " key " is undefined"))))
      (contains? prefix-commands key) (assoc app :prefix key)
      :else (if-let [f (or (when (change-views kind) (change-commands key))
                           (when (= :status kind) (status-commands key))
                           (common-commands key))]
              (f app)
              app))))

(defn handle-key
  "The app after `key` is pressed."
  [app key]
  (let [app (handle-key* (dissoc app :message) key)]
    (cond-> app
      (not (:prompt app)) (dissoc :global-args))))

;;; Drawing

(defn- scroll
  "The view with :top moved so that the cursor is among its `height` lines."
  [{:keys [cursor top] :as view} height]
  (assoc view :top (cond
                     (< cursor top) cursor
                     (>= cursor (+ top height)) (inc (- cursor height))
                     :else top)))

(defn- bottom-lines
  "The lines below the view: the menu, if open, and a line for the prompt or
  message."
  [app]
  (conj (if (:menu app) (menu-lines (shown-menu app) (get-in app [:menu :cursor])) [])
        (cond
          (:prompt app) (str (get-in app [:prompt :label]) (get-in app [:prompt :text]))
          (:prefix app) (:prefix app)
          :else (or (:message app) ""))))

(defn frame
  "The app with its view scrolled to fit `size`, [rows columns], and the
  lines to draw for it. With `styled?`, the lines have escapes for their
  styles and the cursor line is highlighted."
  [app [rows cols] styled?]
  (let [bottom (bottom-lines app)
        height (max 1 (- rows (count bottom)))
        app (update-top app scroll height)
        {:keys [cursor text top]} (top-view app)
        by-line (group-by :line (:spans text))
        view-lines (for [i (range top (+ top height))
                         :let [line (get-in text [:lines i])]]
                     (cond
                       (nil? line) ""
                       (not styled?) line
                       (= i cursor) (render/styled-line (util/pad-end line cols) (by-line i) cols {:reverse true})
                       :else (render/styled-line line (by-line i) cols {})))]
    [app (concat view-lines (map #(subs % 0 (min cols (count %))) bottom))]))

(defn start
  "The app showing the status of `root` on `terminal`."
  [root terminal]
  (push-view {:root root :terminal terminal :views []} {:kind :status}))
