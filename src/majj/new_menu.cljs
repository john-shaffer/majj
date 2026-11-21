(ns majj.new-menu
  "The menu that builds the arguments for `jj new`."
  (:require
   [majj.menu :as menu]
   [majj.menus :as menus]
   [majj.new-options :as new-options]
   [majj.prompt :as prompt]
   [majj.revision-picker :as revision-picker]
   [promesa.core :as p]))

(defn new-menu
  "Shows the jj new menu with `parent` (a revision, see majj.new-options) as
  the starting parent until it's closed, resolving with the `jj new`
  arguments to run, if any. `show-help` shows jj's help for the command."
  [root parent show-help]
  (letfn [(step [options]
            (p/let [id (menu/show-menu (menus/new-menu options))]
              (case id
                nil nil
                :run (new-options/new-args options)
                :parents (p/let [revision (revision-picker/pick-revision root "Parents" (:parents options))]
                           (step (cond-> options
                                   revision (new-options/toggle-parent revision))))
                :message (p/let [message (prompt/prompt-input "Message" {:value (:message options)})]
                           (step (cond-> options
                                   (some? message) (assoc :message (not-empty message)))))
                :edit (step (update options :edit? not))
                (:after :before) (p/let [revision (revision-picker/pick-revision
                                                    root
                                                    (if (= :after id) "Insert after" "Insert before")
                                                    (id options))]
                                   (step (cond-> options
                                           revision (update id new-options/toggle-revision revision))))
                :help (p/do (show-help) (step options))
                :ignore-immutable (step (update options :ignore-immutable? not))
                (step options))))]
    (step (new-options/default-options parent))))
