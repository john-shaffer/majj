(ns majj.integration.status
  (:require
   ["fs" :as fs]
   ["path" :as path]
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.integration.harness :as h :refer [command deftest* includes? is= jj jj-trim ok status-lines status-text wait-for]]
   [majj.util :as util]
   [promesa.core :as p]))

(defn- regex [source & [flags]]
  (js/RegExp. source (or flags "")))

(defn- second-change-line []
  (h/graph-line (status-lines) "Second change"))

(defn- restore-op [saved]
  (jj "op" "restore" saved))

(deftest* "status command opens the status view"
  (fn []
    (p/do
      (command "majj.status")
      (let [doc (.-document (h/active-editor))]
        (is= "majj" (.. doc -uri -scheme))
        (is= "status.majj" (.. doc -uri -path))
        (is= "majj" (.-languageId doc)))
      (wait-for "status to load" #(includes? "Changes:"))
      (let [text (status-text)
            working-copy (jj "log" "--no-graph" "-r" "@" "-T" "change_id.shortest(8)")]
        (h/matches (regex (str "^Working copy\\s+\\(@\\)\\s*: " working-copy
                               "[\\s\\S]*\\nParent commit \\(@-\\): .*\\n\\n"
                               "Working copy changes:\\n\\[ \\] A c\\.txt\\n\\nChanges:"))
                   text)
        (h/matches (regex (str "^@  " working-copy " ") "m") text)
        (doseq [description ["First change" "Second change" "Sibling change" "Descendant change"]]
          (ok (str/includes? text description) (str "missing \"" description "\"")))
        (ok (str/includes? text "feature") "missing bookmark")
        (ok (not (str/includes? text "\u001b")) "escape codes leaked into the text")))))

(deftest* "jj colors are kept as styled spans"
  (fn []
    (let [status (.getStatus (h/api) @h/repo)
          at-line (.findIndex (.-lines status) #(str/starts-with? % "@  "))]
      (ok (.some (.-spans status) #(and (= at-line (.-line %)) (some? (.. % -style -fg))))
          "working copy line has no colors"))))

(deftest* "watch mode picks up operations from the jj CLI"
  (fn []
    (p/do
      (h/set-config "autoRefresh.mode" "watch")
      (jj "describe" "-m" "Described from the CLI")
      (wait-for "the new description" #(includes? "Described from the CLI")))))

(deftest* "watch mode picks up file edits"
  (fn []
    (h/write-file "watched.txt" "x\n")
    (wait-for "the new file" #(includes? "A watched.txt"))))

(deftest* "off mode only refreshes on demand"
  (fn []
    (p/do
      (h/set-config "autoRefresh.mode" "off")
      (h/sleep 500)
      (h/write-file "unwatched.txt" "x\n")
      (h/sleep 1500)
      (ok (not (includes? "unwatched.txt")) "refreshed although auto refresh is off")
      (command "majj.refresh")
      (wait-for "the refresh" #(includes? "A unwatched.txt")))))

(deftest* "poll mode refreshes periodically"
  (fn []
    (p/do
      (h/set-config "autoRefresh.pollInterval" 1)
      (h/set-config "autoRefresh.mode" "poll")
      (h/sleep 500)
      (h/write-file "polled.txt" "x\n")
      (wait-for "the polled file" #(includes? "A polled.txt") 5000))))

(deftest* "revset and limit settings apply to the change graph"
  (fn []
    (p/do
      (h/set-config "autoRefresh.mode" "off")
      (h/set-config "status.revset" "@ | @-")
      (command "majj.refresh")
      (wait-for "the revset" #(includes? "Changes: @ | @-"))
      (ok (includes? "Second change"))
      (ok (not (includes? "Sibling change")))
      (h/set-config "status.revset" "")
      (h/set-config "status.limit" 1)
      (command "majj.refresh")
      ;; Each setting change refreshes, so wait for the one with both
      ;; applied: the header, then a single change's two lines.
      (wait-for "the limit" #(let [changes (h/changes-section)]
                               (and (= "Changes:" (first changes)) (= 3 (count changes))))))))

(deftest* "recent changes are shown even when the log revset hides them"
  (fn []
    (p/do
      (h/set-config "status.limit" nil)
      (jj "config" "set" "--repo" "revsets.log" "@")
      (h/try-finally
        #(p/do
           (command "majj.refresh")
           (wait-for "the recent changes" (fn [] (includes? "First change")))
           (h/set-config "status.recentChanges" 0)
           (command "majj.refresh")
           (wait-for "the recent changes to go" (fn [] (not (includes? "First change")))))
        #(p/do
           (jj "config" "unset" "--repo" "revsets.log")
           (h/set-config "status.recentChanges" nil))))))

(deftest* "tab on elided revisions in the graph shows the changes they stand for, and tab on one of them hides them"
  (fn []
    (p/do
      (h/set-config "autoRefresh.mode" "off")
      (h/set-config "status.revset" "root() | @ | description(substring:\"Sibling change\")")
      (h/try-finally
        #(p/do
           (command "majj.status")
           (wait-for "the revset with elided revisions"
                     (fn [] (and (includes? "Changes: root() | @") (includes? "(elided revisions)"))))
           (ok (not (includes? "First change")))
           (h/select! (util/find-index (fn [l] (str/includes? l "(elided revisions)")) (status-lines)))
           (command "majj.toggleFold")
           (wait-for "the elided changes to appear" (fn [] (includes? "First change")))
           (ok (includes? "Second change"))
           (ok (not (includes? "(elided revisions)")))
           ;; Tab on one of the revealed changes hides them again.
           (h/select! (util/find-index (fn [l] (and (str/includes? l "Second change")
                                                    (not (str/starts-with? l "Parent commit"))))
                                       (status-lines)))
           (command "majj.toggleFold")
           (wait-for "the elision to come back" (fn [] (includes? "(elided revisions)")))
           (ok (not (includes? "First change"))))
        #(p/do
           (h/set-config "status.revset" nil)
           (command "majj.status"))))))

(deftest* "a directory outside any jj repo gets an explanatory status view"
  (fn []
    (let [dir (fs/mkdtempSync (path/join (path/dirname @h/repo) "no-repo-"))]
      (p/let [doc (.openTextDocument vscode/workspace
                                     (.from vscode/Uri #js {:path "status.majj" :query dir :scheme "majj"}))]
        (.showTextDocument vscode/window doc)
        (wait-for "the explanation" #(str/starts-with? (.getText doc) (str "No jj repository in " dir)))
        (ok (str/includes? (.getText doc) "jj git init") (.getText doc))
        (ok (not (str/includes? (.getText doc) "jj failed")) (.getText doc))
        (command "workbench.action.closeActiveEditor")))))

(deftest* "visiting a change in the graph shows it"
  (fn []
    (p/do
      (command "majj.status")
      (wait-for "the graph" #(includes? "Second change"))
      ;; The description line, below the line with the graph node.
      (h/select! (h/graph-line (h/text-lines (.-document (h/active-editor))) "Second change"))
      (command "majj.visit")
      (let [doc (.-document (h/active-editor))]
        (p/do
          (is= "change.majj" (.. doc -uri -path))
          (is= "majj" (.-languageId doc))
          (wait-for "the change" #(str/includes? (.getText doc) "Second change"))
          (h/matches (regex "^Commit ID: " "m") (.getText doc))
          (h/matches (regex (str "^Changes {4}1 file, 1 insertion\\(\\+\\), 0 deletions\\(-\\)\\n"
                                 "new file   b\\.txt \\| 1 \\+\\n@@ ")
                            "m")
                     (.getText doc))
          (ok (not (str/includes? (.getText doc) "diff --git")) (.getText doc))
          (h/no-match #"files? changed" (.getText doc))
          (ok (not (str/includes? (.getText doc) "\u001b")) "escape codes leaked"))))))

(deftest* "[ and ] in change.majj show the previous and next change in a linear chain"
  (fn []
    (let [saved (h/saved-op)
          id-of #(jj-trim "log" "--no-graph" "-r" % "-T" "change_id")
          second-id (id-of "description(exact:\"Second change\n\")")
          first-id (id-of "description(exact:\"First change\n\")")
          shown #(some-> (h/active-editor) .-document .-uri)
          press (fn [command-name expected what]
                  (p/do
                    (command command-name)
                    (wait-for what #(and (= "change.majj" (some-> (shown) .-path))
                                         (= expected (some-> (shown) .-fragment))))))]
      (h/try-finally
        #(p/do
           (command "majj.status")
           (wait-for "the graph" (fn [] (includes? "Second change")))
           (h/select! (second-change-line))
           (command "majj.visit")
           (wait-for "Second change" (fn [] (= second-id (some-> (shown) .-fragment))))
           (press "majj.next" (id-of "@") "the working copy, Second change's only child")
           (press "majj.prev" second-id "Second change again")
           (press "majj.prev" first-id "First change")
           ;; The root doesn't count as a previous change.
           (press "majj.prev" first-id "First change to stay")
           ;; With a second child, First change isn't a chain going forward.
           (jj "new" "--no-edit" first-id "-m" "Another child")
           (press "majj.next" first-id "First change to stay")
           (is= 1 (count (filter (fn [tab] (= "change.majj" (.-label tab)))
                                 (mapcat (fn [group] (.-tabs group))
                                         (.. vscode/window -tabGroups -all))))))
        #(restore-op saved)))))

(deftest* "visiting a working copy change opens the file"
  (fn []
    (p/do
      (command "majj.status")
      (wait-for "the working copy changes" #(includes? "A c.txt"))
      (h/select! (h/line-index "[ ] A c.txt"))
      (command "majj.visit")
      (is= (h/repo-path "c.txt") (.. (h/active-editor) -document -uri -fsPath)))))

(deftest* "visiting a diff line opens its file at that line"
  (fn []
    (let [file-path (h/repo-path "b.txt")
          visit-at (fn [line]
                     (h/select! line)
                     (command "majj.visit"))
          opened (fn []
                   (let [editor (h/active-editor)]
                     [(.. editor -document -uri -fsPath) (.. editor -selection -active -line)]))]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "b.txt" "b0\nb\nb2\n")
        (h/try-finally
          #(p/do
             ;; A working copy diff line in the status view.
             (command "majj.status")
             (wait-for "M b.txt" (fn [] (includes? "[ ] M b.txt")))
             (h/select! (util/index-of (status-lines) "[ ] M b.txt"))
             (command "majj.toggleFold")
             (wait-for "b.txt's diff" (fn [] (includes? "[ ] +b2")))
             (visit-at (util/index-of (status-lines) "[ ] +b2"))
             (is= [file-path 2] (opened))
             ;; A diff line and a file line in change.majj.
             (command "majj.status")
             (visit-at (second-change-line))
             (let [change (.-document (h/active-editor))]
               (p/do
                 (wait-for "the change" (fn [] (str/includes? (.getText change) "+b")))
                 ;; The change's line is where the working copy has it now.
                 (visit-at (util/index-of (h/text-lines change) "+b"))
                 (is= [file-path 1] (opened))
                 (.showTextDocument vscode/window change)
                 (visit-at (util/find-index (fn [l] (str/starts-with? l "new file   b.txt"))
                                            (h/text-lines change)))
                 (is= file-path (first (opened))))))
          #(p/do
             (jj "restore" "b.txt")
             (command "majj.status")
             (wait-for "b.txt restored" (fn [] (not (includes? "b.txt"))))))))))

(deftest* "poll mode refreshes the change view"
  (fn []
    (let [working-copy (jj "log" "--no-graph" "-r" "@" "-T" "change_id")]
      (p/let [doc (.openTextDocument vscode/workspace
                                     (.from vscode/Uri #js {:fragment working-copy
                                                            :path "change.majj"
                                                            :query @h/repo
                                                            :scheme "majj"}))]
        (.showTextDocument vscode/window doc)
        (wait-for "the change" #(str/includes? (.getText doc) "c.txt"))
        (h/set-config "autoRefresh.pollInterval" 1)
        (h/set-config "autoRefresh.mode" "poll")
        (h/sleep 500)
        (h/write-file "polled-change.txt" "x\n")
        (wait-for "the polled file" #(str/includes? (.getText doc) "polled-change.txt") 5000)))))

(deftest* "views open in the editor group that isn't active"
  (fn []
    (p/let [_ (h/set-config "autoRefresh.mode" "off")
            _ (command "workbench.action.closeAllEditors")
            file (.openTextDocument vscode/workspace (h/repo-path "c.txt"))
            one (.-One vscode/ViewColumn)
            two (.-Two vscode/ViewColumn)]
      (.showTextDocument vscode/window file one)
      ;; With one group, the editor splits.
      (command "majj.status")
      (is= two (.-viewColumn (h/active-editor)))
      (command "workbench.action.closeActiveEditor")
      (.showTextDocument vscode/window file two)
      (command "majj.status")
      (is= "majj" (.. (h/active-editor) -document -uri -scheme))
      (is= one (.-viewColumn (h/active-editor)))
      (wait-for "the graph" #(includes? "Second change"))
      (h/select! (h/line-index "[ ] A c.txt"))
      (command "majj.visit")
      (is= (h/repo-path "c.txt") (.. (h/active-editor) -document -uri -fsPath))
      (is= two (.-viewColumn (h/active-editor)))
      ;; An open status view is revealed where it is rather than opened again.
      (command "majj.status")
      (is= "majj" (.. (h/active-editor) -document -uri -scheme))
      (is= one (.-viewColumn (h/active-editor))))))

(deftest* "discarding a working copy file restores it without asking, and jj undo brings it back"
  (fn []
    (let [file-path (h/repo-path "discard-me.txt")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "discard-me.txt" "temp\n")
        (command "majj.status")
        (wait-for "the new file" #(includes? "A discard-me.txt"))
        (let [editor (h/active-editor)
              discard-file (fn []
                             (h/select! editor (util/index-of (h/text-lines (.-document editor))
                                                              "[ ] A discard-me.txt"))
                             (p/do
                               (command "majj.discard")
                               (ok (nil? (.confirmPrompt (h/api))))
                               (wait-for "the file to be discarded" #(not (includes? "discard-me.txt")))
                               (ok (not (fs/existsSync file-path)))))]
          (p/do
            (discard-file)
            (command "majj.undo")
            (is= "temp\n" (h/read-file "discard-me.txt"))
            (wait-for "the file to come back" #(includes? "[ ] A discard-me.txt"))
            ;; Redoing the same restore within the second would recreate the
            ;; undone commit exactly, which jj rejects as "Newly-created commit
            ;; already exists".
            (h/sleep 1100)
            (discard-file)))))))

(deftest* "discarding individual changed lines and selections of changed lines reverts only those lines"
  (fn []
    (p/do
      (h/set-config "autoRefresh.mode" "off")
      (h/write-file "b.txt" "b1\nb2\nb3\n")
      (h/try-finally
        #(p/do
           (command "majj.status")
           (wait-for "M b.txt to appear" (fn [] (includes? "M b.txt")))
           (h/select! (h/line-index "[ ] M b.txt"))
           (command "majj.toggleFold")
           (wait-for "b.txt diff to expand" (fn [] (includes? "[ ] +b1\n[ ] +b2\n[ ] +b3")))
           ;; Discard a single changed line (+b2).
           (h/select! (h/line-index "[ ] +b2"))
           (command "majj.discard")
           (wait-for "b2 to be removed" (fn [] (and (not (includes? "+b2")) (includes? "+b1"))))
           (is= "b1\nb3\n" (h/read-file "b.txt"))
           ;; jj undo brings the discarded line back, and jj redo discards it
           ;; again.
           (command "majj.undo")
           (is= "b1\nb2\nb3\n" (h/read-file "b.txt"))
           (command "majj.redo")
           (is= "b1\nb3\n" (h/read-file "b.txt"))
           (wait-for "b2 to be removed again" (fn [] (and (not (includes? "+b2")) (includes? "+b1"))))
           ;; Discard a selection spanning -b and +b1, restoring b and removing
           ;; b1 while keeping b3.
           (h/select! (h/active-editor) (h/line-index "[ ] -b") (h/line-index "[ ] +b1"))
           (command "majj.discard")
           (wait-for "b restored and b1 removed" (fn [] (and (not (includes? "+b1")) (includes? "+b3"))))
           (is= "b\nb3\n" (h/read-file "b.txt")))
        #(p/do
           (jj "restore" "b.txt")
           (command "majj.refresh")
           (wait-for "b.txt restored" (fn [] (not (includes? "b.txt")))))))))

(deftest* "discarding or restoring changed lines of a symlink restores the link without touching its target"
  (fn []
    (let [target (path/join @h/repo ".." "outside.txt")
          link (h/repo-path "link")
          discard-link-line (fn [command-name]
                              (fs/symlinkSync target link)
                              (p/do
                                (command "majj.status")
                                (wait-for "A link to appear" #(includes? "[ ] A link"))
                                (h/select! (h/line-index "[ ] A link"))
                                (command "majj.toggleFold")
                                (wait-for "link diff to expand" #(includes? (str "[ ] +" target)))
                                (h/select! (h/line-index (str "[ ] +" target)))
                                (command command-name)
                                (wait-for "link to be restored" #(not (includes? "A link")))
                                (ok (not (fs/existsSync link)))
                                (is= "outside\n" (fs/readFileSync target "utf8"))))]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (fs/writeFileSync target "outside\n")
        (h/try-finally
          #(p/do
             (discard-link-line "majj.discard")
             (discard-link-line "majj.restore"))
          #(p/do
             (fs/rmSync link #js {:force true})
             (fs/rmSync target #js {:force true})
             (command "majj.refresh")
             (wait-for "link removed" (fn [] (not (includes? "link"))))))))))

(deftest* "tab shows and hides changed files and chunks in the working copy and in change.majj"
  (fn []
    (p/do
      (h/set-config "autoRefresh.mode" "off")
      (command "majj.status")
      (wait-for "the working copy file" #(includes? "A c.txt"))
      (ok (not (includes? "@@ -0,0 +1,1 @@")))
      ;; Expand c.txt in status.majj.
      (let [status-editor (h/active-editor)
            file-line (h/line-index "[ ] A c.txt")]
        (p/do
          (h/select! status-editor file-line)
          (command "majj.toggleFold")
          (wait-for "c.txt diff to show" #(includes? "[ ] A c.txt\n[ ] @@ -0,0 +1,1 @@ c\n[ ] +c"))
          ;; Collapse the chunk from inside its body; @@ stays visible and the
          ;; cursor returns to the @@ line.
          (h/select! status-editor (+ 2 file-line))
          (command "majj.toggleFold")
          (wait-for "c.txt chunk body to hide" #(not (includes? "+c")))
          (ok (includes? "[ ] A c.txt\n[ ] @@ -0,0 +1,1 @@ c"))
          (is= (inc file-line) (.. status-editor -selection -active -line))
          ;; Expand the chunk again, then collapse the whole file from its
          ;; file line.
          (command "majj.toggleFold")
          (wait-for "c.txt chunk body to show again" #(includes? "+c"))
          (h/select! status-editor file-line)
          (command "majj.toggleFold")
          (wait-for "c.txt diff to hide" #(not (includes? "@@ -0,0 +1,1 @@")))
          ;; Visit a change in the graph and toggle its chunk and file diff in
          ;; change.majj.
          (h/select! status-editor (h/graph-line (h/text-lines (.-document status-editor)) "Second change"))
          (command "majj.visit")
          (let [change-editor (h/active-editor)
                change-doc (.-document change-editor)
                change-text #(.getText change-doc)]
            (p/do
              (is= "change.majj" (.. change-doc -uri -path))
              (wait-for "change diff to load" #(str/includes? (change-text) "+b"))
              ;; Toggle the chunk in change.majj.
              (h/select! change-editor (util/find-index #(str/starts-with? % "@@ ") (h/text-lines change-doc)))
              (command "majj.toggleFold")
              (wait-for "b.txt chunk body to hide" #(not (str/includes? (change-text) "+b")))
              (ok (str/includes? (change-text) "@@ "))
              (command "majj.toggleFold")
              (wait-for "b.txt chunk body to show again" #(str/includes? (change-text) "+b"))
              ;; Toggle the whole file in change.majj.
              (h/select! change-editor (util/find-index #(str/starts-with? % "new file   b.txt")
                                                        (h/text-lines change-doc)))
              (command "majj.toggleFold")
              (wait-for "b.txt diff to hide" #(not (str/includes? (change-text) "@@ ")))
              (ok (str/includes? (change-text) "new file   b.txt | 1 +"))
              (command "majj.toggleFold")
              (wait-for "b.txt diff to show again" #(str/includes? (change-text) "+b")))))))))

(deftest* "editing a change or commit in status.majj runs jj edit on it"
  (fn []
    (let [original (jj-trim "log" "--no-graph" "-r" "@" "-T" "change_id")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "Second change in graph" (fn [] (includes? "Second change")))
             (h/select! (second-change-line))
             (command "majj.edit")
             (wait-for "working copy to become Second change"
                       (fn [] (re-find (regex "^Working copy\\s+\\(@\\)\\s*: .*Second change" "m")
                                       (status-text))))
             (is= "Second change" (jj-trim "log" "--no-graph" "-r" "@" "-T" "description"))
             ;; Edit the parent commit directly from the Parent commit (@-) line
             ;; at the top of status.majj.
             (h/select! (util/find-index (fn [l] (str/starts-with? l "Parent commit (@-):")) (status-lines)))
             (command "majj.edit")
             (wait-for "working copy to become First change"
                       (fn [] (re-find (regex "^Working copy\\s+\\(@\\)\\s*: .*First change" "m")
                                       (status-text))))
             (is= "First change" (jj-trim "log" "--no-graph" "-r" "@" "-T" "description")))
          #(p/do
             (jj "edit" original)
             (command "majj.refresh")
             (wait-for "working copy restored" (fn [] (includes? "A c.txt")))))))))

(deftest* "selecting working copy changes with space then splitting with s and squashing with S"
  (fn []
    (let [saved (h/saved-op)]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "b.txt" "b1\nb2\nb3\n")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "M b.txt to appear" (fn [] (includes? "[ ] M b.txt")))
             (h/select! (h/line-index "[ ] M b.txt"))
             (command "majj.toggleFold")
             (wait-for "b.txt diff to expand" (fn [] (includes? "[ ] +b1\n[ ] +b2\n[ ] +b3")))
             ;; Select a single line (+b2) with space: file and chunk become
             ;; [◐], line becomes [●].
             (h/select! (h/line-index "[ ] +b2"))
             (command "majj.toggleSelect")
             (wait-for "partial selection markers"
                       (fn [] (includes? "[◐] M b.txt\n[◐] @@ -1,1 +1,3 @@ b1\n[ ] -b\n[ ] +b1\n[●] +b2\n[ ] +b3")))
             ;; Toggle the chunk header with space: selects all lines in the
             ;; chunk ([●]), then deselects all ([ ]).
             (h/select! (h/line-index "[◐] @@ -1,1 +1,3 @@ b1"))
             (command "majj.toggleSelect")
             (wait-for "full selection markers"
                       (fn [] (includes? "[●] M b.txt\n[●] @@ -1,1 +1,3 @@ b1\n[●] -b\n[●] +b1\n[●] +b2\n[●] +b3")))
             (command "majj.toggleSelect")
             (wait-for "cleared selection markers" (fn [] (includes? "[ ] M b.txt\n[ ] @@ -1,1 +1,3 @@ b1")))
             ;; Select -b and +b1 and split them into @- with s (majj.split).
             (h/select! (h/active-editor) (h/line-index "[ ] -b") (h/line-index "[ ] +b1"))
             (command "majj.toggleSelect")
             (wait-for "-b and +b1 selected" (fn [] (includes? "[●] -b\n[●] +b1\n[ ] +b2")))
             (command "majj.split")
             (wait-for "split to leave only +b2 and +b3 in @"
                       (fn [] (includes? "[ ] @@ -1,1 +1,3 @@ b1\n     b1\n[ ] +b2\n[ ] +b3")))
             (is= "b1\n" (jj "file" "show" "-r" "@-" "b.txt"))
             ;; Select +b2 and squash it into @- with S (majj.squash).
             (h/select! (h/line-index "[ ] +b2"))
             (command "majj.toggleSelect")
             (wait-for "+b2 selected" (fn [] (includes? "[●] +b2")))
             (command "majj.squash")
             (wait-for "squash to leave only +b3 in @" (fn [] (and (not (includes? "+b2")) (includes? "+b3"))))
             (is= "b1\nb2\n" (jj "file" "show" "-r" "@-" "b.txt"))
             (is= "b1\nb2\nb3\n" (h/read-file "b.txt"))
             ;; The fold state of M b.txt is kept; collapse it before finishing.
             (h/select! (h/line-index "[ ] M b.txt"))
             (command "majj.toggleFold"))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")
             (wait-for "repo restored" (fn [] (and (not (includes? "b.txt")) (includes? "[ ] A c.txt"))))))))))

(deftest* "S on a change squashes the working copy's changes into it"
  (fn []
    (let [saved (h/saved-op)
          first-change "description(exact:\"First change\n\")"]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "into-first.txt" "x\n")
        (h/try-finally
          #(p/do
             ;; Without a description of its own, @ leaves First change's alone.
             (jj "describe" "-m" "")
             (command "majj.status")
             (wait-for "A into-first.txt" (fn [] (includes? "A into-first.txt")))
             (h/select! (h/graph-line (status-lines) "First change"))
             (command "majj.squash")
             (is= "x\n" (jj "file" "show" "-r" first-change "into-first.txt"))
             (is= "true" (jj-trim "log" "--no-graph" "-r" "@" "-T" "empty"))
             (is= "First change" (jj-trim "log" "--no-graph" "-r" first-change "-T" "description")))
          #(p/do
             (restore-op saved)
             (fs/rmSync (h/repo-path "into-first.txt") #js {:force true})
             (command "majj.status")
             (wait-for "repo restored" (fn [] (not (includes? "into-first.txt"))))))))))

(defn- sibling-id []
  (jj-trim "log" "--no-graph" "-r" "description(substring:\"Sibling change\")" "-T" "change_id"))

(defn- answer-prompt
  "Waits for a prompt, checking its title if given, and answers it."
  ([input] (answer-prompt nil input))
  ([title input]
   (p/do
     (wait-for (str "the " (or title "input") " prompt")
               #(let [prompt (.confirmPrompt (h/api))]
                  (if title (= title prompt) (some? prompt))))
     (.answerConfirmation (h/api) input))))

(deftest* "rebasing a change in status.majj prompts for destination and runs jj rebase"
  (fn []
    (let [saved (h/saved-op)]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "Sibling change in graph" (fn [] (includes? "Sibling change")))
             (h/select! (h/graph-line (status-lines) "Sibling change"))
             (let [rebasing (command "majj.rebase")]
               (p/do
                 (answer-prompt (str "Rebase " (sibling-id) " onto") "feature")
                 rebasing))
             (is= "First change" (jj-trim "log" "--no-graph" "-r" "description(substring:\"Sibling change\")-"
                                          "-T" "description"))
             ;; Flag-style input fills in the source revision when omitted.
             (h/select! (h/graph-line (h/text-lines (.-document (h/active-editor))) "Sibling change"))
             (let [rebasing (command "majj.rebase")]
               (p/do
                 (answer-prompt "-r -d root()")
                 rebasing))
             (is= "" (jj-trim "log" "--no-graph" "-r" "description(substring:\"Sibling change\")-"
                              "-T" "description")))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")))))))

(deftest* "setting a bookmark on a change in status.majj prompts for its name and runs jj bookmark set"
  (fn []
    (let [saved (h/saved-op)]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "Sibling change in graph" (fn [] (includes? "Sibling change")))
             (h/select! (h/graph-line (status-lines) "Sibling change"))
             ;; feature is on First change, so this moves it sideways, which jj
             ;; only does with --allow-backwards.
             (let [bookmarking (command "majj.bookmark")]
               (p/do
                 (answer-prompt (str "Set bookmark on " (sibling-id)) "feature")
                 bookmarking))
             (is= (sibling-id) (jj-trim "log" "--no-graph" "-r" "feature" "-T" "change_id")))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")))))))

(deftest* "- n opens a menu that builds the arguments for jj new"
  (fn []
    (let [saved (h/saved-op)
          working-copy (jj-trim "log" "--no-graph" "-r" "@" "-T" "change_id")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "Sibling change in graph" (fn [] (includes? "Sibling change")))
             (h/select! (h/graph-line (status-lines) "Sibling change"))
             (let [menu (command "majj.newMenu")]
               (p/do
                 (answer-prompt "jj new" "h")
                 (wait-for "jj new help"
                           (fn []
                             (some (fn [editor]
                                     (and (= "jj-help.majj" (.. editor -document -uri -path))
                                          (str/includes? (.getText (.-document editor))
                                                         "Create a new, empty change")))
                                   (.-visibleTextEditors vscode/window))))
                 (answer-prompt "jj new" "m")
                 (answer-prompt "Message" "Merged")
                 ;; The first parent picked replaces the change at point, and the
                 ;; next one adds to it. Part of a bookmark's name picks its change.
                 (answer-prompt "jj new" "o")
                 (answer-prompt "Parents" "featu")
                 (answer-prompt "jj new" "r")
                 (answer-prompt "Parents" (sibling-id))
                 (answer-prompt "jj new" "e")
                 (answer-prompt "jj new" "n")
                 menu))
             (is= ["First change" "Sibling change"]
                  (sort (str/split-lines (jj-trim "log" "--no-graph" "-r" "description(substring:\"Merged\")-"
                                                  "-T" "description.first_line() ++ \"\\n\""))))
             (is= working-copy (jj-trim "log" "--no-graph" "-r" "@" "-T" "change_id") "--no-edit moved @"))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")))))))

(deftest* "- n can insert a change before an immutable one with --ignore-immutable"
  (fn []
    (let [saved (h/saved-op)
          sibling-parent #(jj-trim "log" "--no-graph" "-r" "description(substring:\"Sibling change\")-"
                                   "-T" "if(root, \"root\", description)")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (jj "config" "set" "--repo" "revset-aliases.\"immutable_heads()\"" "description(substring:\"Sibling change\")")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "Sibling change in graph" (fn [] (includes? "Sibling change")))
             (h/select! (h/graph-line (status-lines) "Sibling change"))
             (let [menu (command "majj.newMenu")]
               (p/do
                 (answer-prompt "jj new" "B")
                 (answer-prompt "Insert before" (sibling-id))
                 (answer-prompt "jj new" "m")
                 (answer-prompt "Message" "Before the sibling")
                 ;; The option has no key; tests choose it by its ID.
                 (answer-prompt "jj new" "ignore-immutable")
                 (answer-prompt "jj new" "n")
                 menu))
             (is= "Before the sibling" (sibling-parent)))
          #(p/do
             (jj "config" "unset" "--repo" "revset-aliases.\"immutable_heads()\"")
             (restore-op saved)
             (command "majj.refresh")))))))

(deftest* "- e edits an immutable change with --ignore-immutable"
  (fn []
    (let [saved (h/saved-op)
          working-copy #(jj-trim "log" "--no-graph" "-r" "@" "-T" "change_id")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        ;; jj's default log revset leaves out immutable heads.
        (h/set-config "status.revset" "all()")
        (jj "config" "set" "--repo" "revset-aliases.\"immutable_heads()\"" "description(substring:\"Sibling change\")")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "Sibling change in graph" (fn [] (h/graph-line (status-lines) "Sibling change")))
             (h/select! (h/graph-line (status-lines) "Sibling change"))
             (let [menu (command "majj.editMenu")]
               (p/do
                 (answer-prompt "jj edit" "ignore-immutable")
                 (answer-prompt "jj edit" "e")
                 menu))
             (is= (sibling-id) (working-copy)))
          #(p/do
             (jj "config" "unset" "--repo" "revset-aliases.\"immutable_heads()\"")
             (h/set-config "status.revset" nil)
             (restore-op saved)
             (command "majj.refresh")))))))

(deftest* "S, n, and - e in change.majj act on the change it shows"
  (fn []
    (let [saved (h/saved-op)
          id-of #(jj-trim "log" "--no-graph" "-r" % "-T" "change_id")
          first-id (id-of "description(exact:\"First change\n\")")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "into-first.txt" "x\n")
        (h/try-finally
          #(p/do
             ;; Without a description of its own, @ leaves First change's alone.
             (jj "describe" "-m" "")
             (command "majj.status")
             (wait-for "A into-first.txt" (fn [] (includes? "A into-first.txt")))
             (h/select! (h/graph-line (status-lines) "First change"))
             (command "majj.visit")
             (wait-for "First change in change.majj"
                       (fn [] (= first-id (some-> (h/active-editor) .-document .-uri .-fragment))))
             (command "majj.squash")
             (is= "x\n" (jj "file" "show" "-r" first-id "into-first.txt"))
             (is= "true" (jj-trim "log" "--no-graph" "-r" "@" "-T" "empty"))
             (command "majj.new")
             (is= first-id (id-of "@-"))
             (let [menu (command "majj.editMenu")]
               (p/do
                 (answer-prompt "jj edit" "e")
                 menu))
             (is= first-id (id-of "@")))
          #(p/do
             (restore-op saved)
             (fs/rmSync (h/repo-path "into-first.txt") #js {:force true})
             (command "majj.status")
             (wait-for "repo restored" (fn [] (not (includes? "into-first.txt"))))))))))

(deftest* "restoring selected working copy changes or a change at point with X runs jj restore"
  (fn []
    (let [saved (h/saved-op)]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "b.txt" "b1\nb2\nb3\n")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "M b.txt to appear" (fn [] (includes? "[ ] M b.txt")))
             (h/select! (h/line-index "[ ] M b.txt"))
             (command "majj.toggleFold")
             (wait-for "b.txt diff to expand" (fn [] (includes? "[ ] +b1\n[ ] +b2\n[ ] +b3")))
             ;; Select +b2 with space and restore it with X (majj.restore).
             (h/select! (h/line-index "[ ] +b2"))
             (command "majj.toggleSelect")
             (wait-for "+b2 selected" (fn [] (includes? "[●] +b2")))
             (command "majj.restore")
             (wait-for "+b2 restored" (fn [] (and (not (includes? "+b2")) (includes? "[ ] +b1\n[ ] +b3"))))
             (is= "b1\nb3\n" (h/read-file "b.txt"))
             ;; Collapse M b.txt before restoring a change in the graph.
             (h/select! (h/line-index "[ ] M b.txt"))
             (command "majj.toggleFold")
             (wait-for "b.txt diff to collapse" (fn [] (not (includes? "+b1"))))
             ;; Restore a change in the graph (Second change) with X
             ;; (`jj restore -c`).
             (h/select! (second-change-line))
             (command "majj.restore")
             (wait-for "Second change to become empty" (fn [] (includes? "(empty) Second change")))
             ;; Undo and redo with ctrl+z (majj.undo) and ctrl+y (majj.redo).
             (command "majj.undo")
             (wait-for "undo to restore Second change" (fn [] (not (includes? "(empty) Second change"))))
             (command "majj.redo")
             (wait-for "redo to empty Second change again" (fn [] (includes? "(empty) Second change"))))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")
             (wait-for "repo restored" (fn [] (and (not (includes? "b.txt"))
                                                   (not (includes? "(empty) Second")))))))))))

(deftest* "k on a change in status.majj abandons it with jj abandon"
  (fn []
    (let [saved (h/saved-op)]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "Sibling change in graph" (fn [] (includes? "Sibling change")))
             (h/select! (h/graph-line (status-lines) "Sibling change"))
             (command "majj.discard")
             (wait-for "Sibling change to be abandoned" (fn [] (not (includes? "Sibling change")))))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")
             (wait-for "Sibling change restored" (fn [] (includes? "Sibling change")))))))))

(deftest* "k on a selection of working copy files discards them all, and jj undo brings them back"
  (fn []
    (let [saved (h/saved-op)]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "range-1.txt" "1\n")
        (h/write-file "range-2.txt" "2\n")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "the new files" (fn [] (includes? "[ ] A range-2.txt")))
             (h/select! (h/active-editor) (h/line-index "[ ] A range-1.txt") (h/line-index "[ ] A range-2.txt"))
             (command "majj.discard")
             (wait-for "the files to be discarded" (fn [] (not (includes? "range-"))))
             (ok (not (fs/existsSync (h/repo-path "range-1.txt"))))
             (ok (not (fs/existsSync (h/repo-path "range-2.txt"))))
             (command "majj.undo")
             (is= "1\n" (h/read-file "range-1.txt"))
             (is= "2\n" (h/read-file "range-2.txt")))
          ;; Removing the files and snapshotting would, within the same
          ;; second, make the very commit that discarding them did, which jj
          ;; refuses as already existing. Restoring the operation removes them
          ;; without a new commit.
          #(p/do
             (restore-op saved)
             (command "majj.refresh")
             (wait-for "files removed" (fn [] (not (includes? "range-"))))))))))

(deftest* "k on a selection of changes in status.majj abandons them all"
  (fn []
    (let [saved (h/saved-op)]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (jj "new" "--no-edit" "root()" "-m" "Range one")
        (jj "new" "--no-edit" "description(exact:\"Range one\n\")" "-m" "Range two")
        (h/try-finally
          #(p/do
             (command "majj.status")
             (wait-for "the new changes in graph" (fn [] (includes? "Range two")))
             (h/select! (h/active-editor)
                        (h/graph-line (status-lines) "Range two")
                        (h/graph-line (status-lines) "Range one"))
             (command "majj.discard")
             (wait-for "the changes to be abandoned" (fn [] (not (includes? "Range "))))
             (ok (includes? "Sibling change") "abandoned a change outside the selection"))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")))))))

(deftest* "a absorbs the change at point, or the working copy, into the ancestors that last changed those lines"
  (fn []
    (let [saved (h/saved-op)
          second-b #(jj "file" "show" "-r" "description(exact:\"Second change\n\")" "b.txt")
          line-of #(h/graph-line (status-lines) %)
          absorb-at (fn [line]
                      (h/select! line)
                      (command "majj.absorb"))]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             ;; From the working copy, with the cursor on its changes.
             (h/write-file "b.txt" "from working copy\n")
             (command "majj.status")
             (wait-for "M b.txt to appear" (fn [] (includes? "[ ] M b.txt")))
             (absorb-at (util/index-of (status-lines) "[ ] M b.txt"))
             (is= "from working copy\n" (second-b))
             (wait-for "b.txt to leave the working copy" (fn [] (not (includes? "M b.txt"))))
             ;; From a change in the graph.
             (h/write-file "b.txt" "from a change\n")
             (jj "commit" "-m" "Absorb me")
             (command "majj.status")
             (wait-for "Absorb me in graph" (fn [] (>= (line-of "Absorb me") 0)))
             (absorb-at (line-of "Absorb me"))
             (is= "from a change\n" (second-b))
             (let [absorbed (util/lines (jj "diff" "--name-only" "-r" "description(exact:\"Absorb me\n\")"))]
               (ok (not (some #{"b.txt"} absorbed)) (str/join "\n" absorbed))))
          #(p/do
             (restore-op saved)
             (command "majj.status")
             (wait-for "repo restored" (fn [] (and (not (includes? "b.txt")) (not (includes? "Absorb me")))))))))))

(deftest* "d edits the description of the change at point, or of the working copy, in the description editor"
  (fn []
    (let [saved (h/saved-op)
          ;; `edit` returns the range of the description to replace and its
          ;; new text.
          describe-at (fn [line-in edit]
                        (p/do
                          (command "majj.status")
                          (wait-for "the graph" #(includes? "Changes:"))
                          (h/select! (line-in (status-lines)))
                          (let [describing (command "majj.describe")]
                            (p/do
                              (wait-for "the description editor" #(= "jjdescription" (h/active-language)))
                              (let [editor (h/active-editor)
                                    [range new-text] (edit (.-document editor))]
                                (.edit editor #(.replace ^js % range new-text)))
                              (command "majj.finishEditing")
                              describing))))]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             ;; A change in the graph: its description is there to edit, with
             ;; its diff below.
             (describe-at (fn [lines] (h/graph-line lines "Second change"))
                          (fn [doc]
                            (h/matches (regex "^Second change\\n[\\s\\S]*JJ: ignore-rest\\n[\\s\\S]*\\+b\\n")
                                       (.getText doc))
                            [(.-range (.lineAt doc 0)) "Renamed second change"]))
             (is= "Renamed second change\n" (jj "log" "--no-graph" "-r" "@-" "-T" "description"))
             ;; The working copy, from one of its files. Clearing the
             ;; description is allowed here.
             (jj "describe" "-m" "To be cleared")
             (describe-at (fn [lines] (util/index-of lines "[ ] A c.txt"))
                          (fn [doc] [(.-range (.lineAt doc 0)) ""]))
             (is= "" (jj "log" "--no-graph" "-r" "@" "-T" "description")))
          #(p/do
             (restore-op saved)
             (command "majj.status")
             (wait-for "repo restored" (fn [] (includes? "Second change")))))))))

(deftest* "n starts a new change on the change at point, or on the working copy"
  (fn []
    (let [saved (h/saved-op)
          log (fn [rev template] (jj-trim "log" "--no-graph" "-r" rev "-T" template))
          new-at (fn [line-in]
                   (p/do
                     (command "majj.status")
                     (wait-for "the graph" #(includes? "Changes:"))
                     (h/select! (line-in (status-lines)))
                     (command "majj.new")))]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(let [working-copy (log "@" "change_id")]
             (p/do
               (new-at (fn [lines] (util/index-of lines "[ ] A c.txt")))
               (is= working-copy (log "@-" "change_id"))
               (is= "true|" (log "@" "empty ++ \"|\" ++ description"))
               (new-at (fn [lines] (h/graph-line lines "Second change")))
               (is= "Second change" (log "@-" "description"))
               (is= "true|" (log "@" "empty ++ \"|\" ++ description"))))
          #(p/do
             (restore-op saved)
             (command "majj.status")
             (wait-for "repo restored" (fn [] (includes? "[ ] A c.txt")))))))))

(deftest* "] and [ move the working copy to the next and previous change"
  (fn []
    (let [saved (h/saved-op)
          parent #(jj-trim "log" "--no-graph" "-r" "@-" "-T" "change_id")
          original (jj-trim "log" "--no-graph" "-r" "@" "-T" "change_id")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             ;; prev and next move relative to @-, as from an empty change on
             ;; top of the work.
             (jj "new")
             (command "majj.status")
             (wait-for "the graph" (fn [] (includes? "Changes:")))
             (command "majj.next")
             (is= "Descendant change" (jj-trim "log" "--no-graph" "-r" "@-" "-T" "description"))
             (wait-for "the view to refresh"
                       (fn [] (re-find (regex "^Parent commit \\(@-\\): .*Descendant change" "m") (status-text))))
             (command "majj.prev")
             (is= original (parent)))
          #(p/do
             (restore-op saved)
             (command "majj.status")
             (wait-for "repo restored" (fn [] (includes? "[ ] A c.txt")))))))))

(deftest* "committing with c opens a description editor only when the working copy has no description"
  (fn []
    (let [saved (h/saved-op)
          description #(jj-trim "log" "--no-graph" "-r" % "-T" "description")
          empty-change? #(= "true" (jj-trim "log" "--no-graph" "-r" % "-T" "empty"))
          ;; The commit command's promise, in a vector since a promise would
          ;; be awaited, and that waits until editing finishes.
          start-commit (fn []
                         (p/do
                           (command "majj.status")
                           (let [committing (command "majj.commit")]
                             (p/do
                               (wait-for "the description editor" #(= "jjdescription" (h/active-language)))
                               [committing]))))]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/try-finally
          #(p/do
             (jj "describe" "-m" "")
             (command "majj.status")
             (wait-for "A c.txt to appear" (fn [] (includes? "[ ] A c.txt")))
             ;; ctrl+c ctrl+k cancels, even after editing.
             (p/let [[committing] (start-commit)
                     draft (.getText (.-document (h/active-editor)))]
               (h/matches (regex "^JJ: This commit contains the following changes:\\nJJ: {5}A c\\.txt$" "m")
                          draft)
               (h/matches (regex (str "\\nJJ: ignore-rest\\nJJ: Do not modify or remove the line above\\.\\n"
                                      "JJ: Everything below it will be ignored\\.\\n"
                                      "diff --git a\\/c\\.txt b\\/c\\.txt\\n(.*\\n)*?@@ -0,0 \\+1,1 @@ c\\n\\+c\\n"))
                          draft)
               (h/insert-at-start! "Cancelled message")
               (command "majj.cancelEditing")
               committing
               (ok (not (empty-change? "@")))
               (is= "" (description "@")))
             ;; Finishing without writing a description cancels too.
             (p/let [[committing] (start-commit)]
               (command "majj.finishEditing")
               committing
               (ok (not (empty-change? "@"))))
             ;; ctrl+c ctrl+c commits with the edited description.
             (p/let [[committing] (start-commit)]
               (h/insert-at-start! "Committed from majj")
               (command "majj.finishEditing")
               committing
               (is= "Committed from majj" (description "@-"))
               (is= "" (description "@"))
               (wait-for "c.txt to leave the working copy" (fn [] (not (includes? "A c.txt"))))
               (ok (not (some (fn [group]
                                (some (fn [tab] (str/ends-with? (.-label tab) ".jjdescription"))
                                      (.-tabs group)))
                              (.. vscode/window -tabGroups -all)))))
             ;; An existing description is kept without opening the editor.
             (h/write-file "described.txt" "x\n")
             (jj "describe" "-m" "Already described")
             (command "majj.status")
             (command "majj.commit")
             (h/not=* "jjdescription" (h/active-language))
             (is= "Already described" (description "@-"))
             (ok (not (empty-change? "@-")))
             (is= "" (description "@")))
          #(p/do
             (restore-op saved)
             (command "majj.refresh")
             (wait-for "repo restored" (fn [] (includes? "[ ] A c.txt")))))))))

(deftest* "committing with c commits only the selected changes when there are any"
  (fn []
    (let [saved (h/saved-op)
          changed-files #(vec (sort (str/split-lines (jj-trim "diff" "-r" % "--name-only"))))
          ;; The editor tab replaces the status view's TextEditor, so look it
          ;; up each time.
          line-of #(util/index-of (status-lines) %)
          run-at (fn [line command-name]
                   (h/select! line)
                   (command command-name))
          select #(run-at % "majj.toggleSelect")]
      (p/do
        (h/set-config "autoRefresh.mode" "off")
        (h/write-file "b.txt" "b1\nb2\nb3\n")
        (h/try-finally
          #(p/do
             (jj "describe" "-m" "")
             (command "majj.status")
             (wait-for "M b.txt to appear" (fn [] (includes? "[ ] M b.txt")))
             (run-at (line-of "[ ] M b.txt") "majj.toggleFold")
             (wait-for "b.txt diff to expand" (fn [] (includes? "[ ] +b2")))
             (select (line-of "[ ] +b2"))
             (wait-for "+b2 to be selected" (fn [] (includes? "[●] +b2")))
             ;; The editor shows only the selected changes.
             (let [committing (command "majj.commit")]
               (p/do
                 (wait-for "the description editor" (fn [] (= "jjdescription" (h/active-language))))
                 (let [diff (aget (.split (.getText (.-document (h/active-editor))) "JJ: ignore-rest") 1)]
                   (ok (and (str/includes? diff "+b2")
                            (not (str/includes? diff "+b1"))
                            (not (str/includes? diff "c.txt")))
                       diff))
                 (h/insert-at-start! "Selected line")
                 (command "majj.finishEditing")
                 committing))
             (is= "Selected line" (jj-trim "log" "--no-graph" "-r" "@-" "-T" "description"))
             (is= "b\nb2\n" (jj "file" "show" "-r" "@-" "b.txt"))
             (ok (some #{"c.txt"} (changed-files "@")))
             (is= "b1\nb2\nb3\n" (h/read-file "b.txt"))
             ;; With a description already, a selected file is committed without
             ;; the editor.
             (jj "describe" "-m" "Selected file")
             (command "majj.status")
             (wait-for "selection cleared" (fn [] (and (includes? "[ ] A c.txt") (not (includes? "[●]")))))
             (select (line-of "[ ] A c.txt"))
             (wait-for "c.txt to be selected" (fn [] (includes? "[●] A c.txt")))
             (command "majj.commit")
             (is= "Selected file" (jj-trim "log" "--no-graph" "-r" "@-" "-T" "description"))
             (is= ["c.txt"] (changed-files "@-"))
             (ok (some #{"b.txt"} (changed-files "@"))))
          #(p/do
             (restore-op saved)
             (jj "restore" "b.txt")
             (command "majj.status")
             (wait-for "repo restored" (fn [] (and (includes? "[ ] A c.txt") (not (includes? "b.txt")))))))))))

(deftest* "help command opens help.majj with the essential commands"
  (fn []
    (p/do
      (command "majj.status")
      (command "majj.help")
      (let [doc (.-document (h/active-editor))]
        (p/do
          (is= "majj" (.. doc -uri -scheme))
          (is= "help.majj" (.. doc -uri -path))
          (is= "majj" (.-languageId doc))
          (wait-for "help to load" #(str/includes? (.getText doc) "Essential commands"))
          (is= (str/join "\n" ["Essential commands"
                               "  g        refresh current buffer"
                               "  TAB      toggle section at point"
                               "  SPC      toggle selection at point"
                               "  RET      visit thing at point"
                               "  a        absorb change at point"
                               "  b        set bookmark on change at point"
                               "  c        commit working copy"
                               "  d        describe change at point"
                               "  e        edit change at point"
                               "  k        discard or abandon at point"
                               "  n        new change on change at point"
                               "  - n      new change with arguments"
                               "  r        rebase change at point"
                               "  s        split selected changes"
                               "  S        squash changes"
                               "  X        restore changes"
                               "  [        move to previous change"
                               "  ]        move to next change"
                               "  ctrl+z   undo last operation"
                               "  ctrl+y   redo last undone operation"
                               "  q        exit / close majj view"])
               (.getText doc)))))))
