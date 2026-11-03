(ns majj.cli.editor
  "Runs the user's editor the way jj would, for descriptions and for files.

  jj decides which editor to use (JJ_EDITOR, the ui.editor setting, VISUAL,
  EDITOR, or nano), so majj asks jj for the resulting ui.editor and then runs
  that command itself, as jj's TextEditor does: a string is split into
  words, `$path` and `$line` in the arguments are replaced, and the path is
  added at the end unless an argument used it.

  An editor is a map of :args, the command and its arguments, and :env."
  (:require
   [clojure.data.json :as json]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [majj.cli.jj :as jj]
   [majj.description :as description])
  (:import
   (java.io File FileInputStream)
   (java.lang ProcessBuilder$Redirect)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

(defn- shlex-split
  "`s` split into words like a POSIX shell would, as the Rust shlex crate
  that jj uses does, or nil if its quotes aren't closed."
  [s]
  (loop [[c & more :as chars] (seq s)
         words []
         word nil
         quote nil]
    (cond
      (nil? chars) (when-not quote (cond-> words word (conj word)))

      (= \' quote) (if (= \' c)
                     (recur more words word nil)
                     (recur more words (str word c) quote))

      (= \" quote) (cond
                     (= \" c) (recur more words word nil)
                     (and (= \\ c) (contains? #{\$ \` \" \\} (first more)))
                     (recur (rest more) words (str word (first more)) quote)
                     (and (= \\ c) (= \newline (first more))) (recur (rest more) words word quote)
                     :else (recur more words (str word c) quote))

      (contains? #{\space \tab \newline} c) (recur more (cond-> words word (conj word)) nil nil)
      (and (= \# c) (nil? word)) (recur (drop-while #(not= \newline %) more) words nil nil)
      (#{\' \"} c) (recur more words (str word) c)
      (= \\ c) (when more (recur (rest more) words (str word (first more)) nil))
      :else (recur more words (str word c) nil))))

(defn split-command
  "The words of a command given as a string, as jj splits them: by shell
  rules if it has quotes, and otherwise at each space."
  [s]
  (or (when (or (str/includes? s "\"") (str/includes? s "'"))
        (seq (shlex-split s)))
      (str/split s #" " -1)))

(defn parse-editor
  "The editor for the `[name value]` pairs that jj lists for ui.editor, with
  values in JSON: the setting itself, or for the {command, env} form, a pair
  for each of its keys."
  [entries]
  (reduce (fn [editor [name value]]
            (let [value (json/read-str value)]
              (cond
                (= "ui.editor" name) (assoc editor :args (if (string? value) (split-command value) value))
                (= "ui.editor.command" name) (assoc editor :args value)
                (str/starts-with? name "ui.editor.env.")
                (assoc-in editor [:env (subs name (count "ui.editor.env."))] value)
                :else editor)))
          {:args [] :env {}}
          entries))

(defn resolve-editor
  "The editor that jj would use in `cwd`."
  [cwd]
  (let [out (jj/run-jj cwd ["config" "list" "--include-defaults"
                            "-T" "name ++ \"\\t\" ++ json(value) ++ \"\\n\""
                            "ui.editor"])
        editor (parse-editor (for [line (str/split-lines out)
                                   :let [[name value] (str/split line #"\t" 2)]
                                   :when value]
                               [name value]))]
    (if (seq (:args editor))
      editor
      (throw (ex-info "jj has no editor set in ui.editor" {})))))

(def ^:private variable-re #"\$([a-z0-9_]+)\b")

(defn command
  "The command that opens `path` at `line` in `editor`, as jj's TextEditor
  builds it."
  [{:keys [args]} path line]
  (let [vars {"line" (str line) "path" path}
        uses-path? (some #(some (fn [[_ var]] (= "path" var)) (re-seq variable-re %)) (rest args))
        interpolated (mapv (fn [arg]
                             (str/replace arg variable-re
                                          (fn [[m var]] (get vars var m))))
                           args)]
    (cond-> interpolated
      (not uses-path?) (conj path))))

(defn- tty-available? []
  (try
    (.close (FileInputStream. "/dev/tty"))
    true
    (catch Exception _ false)))

(defn run-editor
  "Opens `path` at `line` in `editor`, on the terminal even when this
  process's own input and output aren't it. Returns whether the editor
  succeeded."
  [{:keys [env] :as editor} path line]
  (let [pb (ProcessBuilder. ^java.util.List (command editor path line))
        tty (File. "/dev/tty")]
    (.putAll (.environment pb) env)
    (if (tty-available?)
      (doto pb
        (.redirectInput tty)
        (.redirectOutput tty)
        (.redirectError tty))
      (.inheritIO pb))
    (zero? (.waitFor (.start pb)))))

(defn- self-command
  "The command that runs this program."
  []
  (if (System/getProperty "org.graalvm.nativeimage.imagecode")
    [(.get (.command (.info (java.lang.ProcessHandle/current))))]
    [(str (System/getProperty "java.home") "/bin/java")
     "-cp" (System/getProperty "java.class.path")
     "clojure.main" "-m" "majj.cli"]))

(def helper-flag
  "The argument that makes majj act as jj's editor (see `helper-main`)."
  "--edit-description")

(defn helper-main
  "Edits the description at `path` for jj, as jj's editor while majj runs a
  command with `run-with-editor`. The editor and options come from the
  environment. Writes whether to finish or cancel to $MAJJ_EDITOR_RESULT and
  returns the exit status that makes jj go ahead or abort."
  [path]
  (let [editor (edn/read-string (System/getenv "MAJJ_EDITOR"))
        finished? (and (run-editor editor path 1)
                       (or (= "1" (System/getenv "MAJJ_ALLOW_EMPTY"))
                           ;; jj would otherwise go ahead with an empty
                           ;; description.
                           (description/described? (slurp path))))]
    (spit (System/getenv "MAJJ_EDITOR_RESULT") (if finished? "finish" "cancel"))
    (if finished? 0 1)))

(defn run-with-editor
  "Runs jj with `args` in `cwd`, editing any description jj asks for in the
  user's editor, with the diff of the commit being described below it.
  Returns false if the edit was cancelled, which finishing with an empty
  description counts as unless :allow-empty?."
  ([cwd args] (run-with-editor cwd args {}))
  ([cwd args {:keys [allow-empty?]}]
   (let [editor (resolve-editor cwd)
         result (.toFile (Files/createTempFile "majj-editor-" ".result" (make-array FileAttribute 0)))]
     (try
       (jj/run-jj cwd
                  (description/editor-args args
                                           (conj (self-command) helper-flag)
                                           (jj/config-get cwd "templates.draft_commit_description"))
                  {:env {"MAJJ_ALLOW_EMPTY" (if allow-empty? "1" "")
                         "MAJJ_EDITOR" (pr-str editor)
                         "MAJJ_EDITOR_RESULT" (str result)}})
       true
       (catch Exception e
         (if (= "cancel" (slurp result))
           false
           (throw e)))
       (finally
         (io/delete-file result true))))))
