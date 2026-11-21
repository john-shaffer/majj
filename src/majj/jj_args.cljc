(ns majj.jj-args
  "Arguments and templates for the jj commands majj runs."
  (:require
   [clojure.string :as str]
   [majj.util :as util]))

(def entry-id
  "A template for the ID majj uses for a commit: its change ID, or for a
  divergent change, which that ID doesn't identify, its commit ID."
  "stringify(if(divergent, commit_id, change_id))")

(defn- quote-string
  "A string literal for a revset or fileset."
  [s]
  (str "\"" (-> s
                (str/replace "\\" "\\\\")
                (str/replace "\"" "\\\"")) "\""))

(defn bookmark-revset
  "A revset for the changes with a local or remote bookmark whose name
  contains `text`, ignoring case. With `name@remote` text, it's remote
  bookmarks whose name contains `name` on a remote whose name contains
  `remote`."
  [text]
  (let [pattern #(str "substring-i:" (quote-string %))]
    (if-let [[_ name remote] (re-matches #"(.*)@([^@]*)" text)]
      (str "remote_bookmarks(" (pattern name) ", " (pattern remote) ")")
      (str "bookmarks(" (pattern text) ") | remote_bookmarks(" (pattern text) ")"))))

(defn fileset
  "A `root-file:` fileset pattern for an exact workspace-relative path."
  [file]
  (str "root-file:" (quote-string file)))

(defn diff-to-working-copy-args
  "`jj diff` arguments for how `file` changed from `change` to the working
  copy."
  [change file]
  ["diff" "--git" "--from" change "--to" "@" "--" (fileset file)])

(def ^:private rebase-source-flags
  #{"-b" "--branch" "-r" "--revision" "-s" "--source"})

(defn- unquote* [token]
  (if (and (> (count token) 1)
           (or (and (str/starts-with? token "\"") (str/ends-with? token "\""))
               (and (str/starts-with? token "'") (str/ends-with? token "'"))))
    (subs token 1 (dec (count token)))
    token))

(defn rebase-args
  "`jj rebase` arguments for rebasing `source` according to `input`. Plain
  revset input defaults to `-s <source> -d <input>`; flag input such as
  `-r -d main`, `-A main`, or `-r x -d y` inserts `source` when no source
  revision was given."
  [source input]
  (let [trimmed (str/trim input)
        tokens (mapv unquote* (re-seq #"\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'|\S+" trimmed))]
    (cond
      (empty? tokens) []
      (not-any? #(str/starts-with? % "-") tokens) ["rebase" "-s" source "-d" trimmed]
      :else
      (let [[args has-source?]
            (reduce (fn [[args has-source?] [i token]]
                      (if (rebase-source-flags token)
                        (let [next-token (get tokens (inc i))]
                          [(cond-> (conj args token)
                             (or (nil? next-token) (str/starts-with? next-token "-")) (conj source))
                           true])
                        [(conj args token) has-source?]))
                    [[] false]
                    (map-indexed vector tokens))]
        (into (if has-source? ["rebase"] ["rebase" "-s" source]) args)))))

(defn selection-args
  "The arguments that limit a jj command to `selection`, a map of :paths
  (workspace-relative, including both sides of renames) and :partial-files
  (path to the content to give it, for partially selected files). Partially
  selected files' content is copied from `staged-dir` by a diff editor."
  [{:keys [partial-files paths]} staged-dir]
  (let [filesets (map fileset paths)]
    (if (empty? partial-files)
      (into ["--"] filesets)
      (into ["--tool" "majj"
             "--config" "merge-tools.majj.program=\"cp\""
             "--config" (str "merge-tools.majj.edit-args="
                             (util/json-str ["-rf" (str staged-dir "/.") "$right/"]))
             "--"]
            filesets))))
