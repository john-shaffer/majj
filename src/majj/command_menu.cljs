(ns majj.command-menu
  "The menus that `-` and the key of a command that can rewrite immutable
  changes open (see majj.menus/command-menus)."
  (:require
   [majj.menu :as menu]
   [majj.menus :as menus]
   [promesa.core :as p]))

(defn command-menu
  "Shows the menu of the command with `key` until it's closed, resolving
  with its options if the command is to run. `show-help` shows jj's help for
  the command."
  [key show-help]
  (letfn [(step [options]
            (p/let [id (menu/show-menu (menus/command-menu key options))]
              (case id
                nil nil
                :help (p/do (show-help) (step options))
                :ignore-immutable (step (update options :ignore-immutable? not))
                :run options
                (step options))))]
    (step {:ignore-immutable? false})))
