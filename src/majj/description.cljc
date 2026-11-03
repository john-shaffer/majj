(ns majj.description
  "Descriptions that majj edits for jj."
  (:require
   [clojure.string :as str]
   [majj.util :as util]))

(defn- ignore-rest?
  "Whether jj drops this line and everything after it."
  [line]
  (= "JJ: ignore-rest" (str/trim line)))

(def ^:private verbose-header
  ["JJ: ignore-rest"
   "JJ: Do not modify or remove the line above."
   "JJ: Everything below it will be ignored."])

(defn with-diff
  "Adds the diff to the draft description `template`, after a line that makes
  jj ignore it. The template renders the commit jj is about to describe, so
  this is its exact diff even when only some changes go into it. A template
  that already has an ignore-rest line is left alone."
  [template]
  (if (str/includes? template "ignore-rest")
    template
    (str "concat(" template ", "
         (util/json-str (str "\n" (str/join "\n" verbose-header) "\n"))
         ", self.diff().git())")))

(defn described?
  "Whether a saved description has any text that jj would keep."
  [text]
  (let [lines (util/lines text)
        end (util/find-index ignore-rest? lines)]
    (boolean (some #(and (not (str/starts-with? % "JJ:")) (not (str/blank? %)))
                   (if (neg? end) lines (take end lines))))))

(defn editor-args
  "`args` for jj with `editor` (a sequence of strings) as jj's editor, and
  `draft-template` as the draft description template. jj ignores --config
  options before the subcommand when there are any after it, as there are for
  a selection, so these go after it too."
  [[subcommand & more] editor draft-template]
  (into [subcommand
         "--config" (str "ui.editor=" (util/json-str editor))
         "--config" (str "templates.draft_commit_description="
                         (util/json-str (with-diff draft-template)))]
        more))
