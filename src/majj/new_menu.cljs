(ns majj.new-menu
  "The menu that builds the arguments for `jj new`."
  (:require
   [clojure.string :as str]
   [majj.menu :as menu]
   [majj.new-options :as new-options]
   [majj.prompt :as prompt]
   [majj.revision-picker :as revision-picker]
   [promesa.core :as p]))

(defn- labels [revisions]
  (str/join ", " (map :label revisions)))

(defn- sections [options]
  [{:entries [{:description "Parents"
               :keys ["o" "r"]
               :value (if (new-options/parents-unused? options)
                        "(not used with -A or -B)"
                        (labels (:parents options)))}
              {:description "Message" :keys ["m"] :value (or (:message options) "")}
              {:description "Edit the new change"
               :keys ["e"]
               :value (if (:edit? options) "on" "off (--no-edit)")}
              {:description "Insert after" :keys ["A"] :value (labels (:after options))}
              {:description "Insert before" :keys ["B"] :value (labels (:before options))}]
    :title "Arguments"}
   {:entries [{:description "Create the new change" :keys ["n"]}
              {:description "Show help for jj new" :keys ["h" "?"]}]
    :title "Actions"}])

(defn new-menu
  "Shows the jj new menu with `parent` (a revision, see majj.new-options) as
  the starting parent until it's closed, resolving with the `jj new`
  arguments to run, if any. `show-help` shows jj's help for the command."
  [root parent show-help]
  (letfn [(step [options]
            (p/let [k (menu/show-menu "jj new" (sections options))]
              (case k
                nil nil
                "n" (new-options/new-args options)
                "o" (p/let [revision (revision-picker/pick-revision root "Parents" (:parents options))]
                      (step (cond-> options
                              revision (new-options/toggle-parent revision))))
                "m" (p/let [message (prompt/prompt-input "Message" {:value (:message options)})]
                      (step (cond-> options
                              (some? message) (assoc :message (not-empty message)))))
                "e" (step (update options :edit? not))
                ("A" "B") (let [field (if (= "A" k) :after :before)]
                            (p/let [revision (revision-picker/pick-revision
                                               root
                                               (if (= "A" k) "Insert after" "Insert before")
                                               (field options))]
                              (step (cond-> options
                                      revision (update field new-options/toggle-revision revision)))))
                "h" (p/do (show-help) (step options))
                (step options))))]
    (step (new-options/default-options parent))))
