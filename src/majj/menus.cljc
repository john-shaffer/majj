(ns majj.menus
  "The menus that `-` and a command's key open to set the command's
  arguments before running it, like magit's transient menus.

  A menu is a :title and :sections, each a map of :title and :entries. An
  entry is a map of its :id, the :keys that choose it, its :description,
  and the current :value of an option, if any. Rarely used entries have no
  keys, and are chosen by moving to them."
  (:require
   [clojure.string :as str]
   [majj.new-options :as new-options]))

(defn- labels [revisions]
  (str/join ", " (map :label revisions)))

(defn- help-entry [command]
  {:description (str "Show help for jj " command) :id :help :keys ["h" "?"]})

(defn- ignore-immutable-entry [ignore-immutable?]
  {:description "Ignore immutable changes"
   :id :ignore-immutable
   :keys []
   :value (if ignore-immutable? "on (--ignore-immutable)" "off")})

(defn new-menu
  "The jj new menu for `options` (see majj.new-options)."
  [options]
  {:sections [{:entries [{:description "Parents"
                          :id :parents
                          :keys ["o" "r"]
                          :value (if (new-options/parents-unused? options)
                                   "(not used with -A or -B)"
                                   (labels (:parents options)))}
                         {:description "Message" :id :message :keys ["m"] :value (or (:message options) "")}
                         {:description "Edit the new change"
                          :id :edit
                          :keys ["e"]
                          :value (if (:edit? options) "on" "off (--no-edit)")}
                         {:description "Insert after" :id :after :keys ["A"] :value (labels (:after options))}
                         {:description "Insert before" :id :before :keys ["B"] :value (labels (:before options))}
                         (ignore-immutable-entry (:ignore-immutable? options))]
               :title "Arguments"}
              {:entries [{:description "Create the new change" :id :run :keys ["n"]}
                         (help-entry "new")]
               :title "Actions"}]
   :title "jj new"})

(defn entries
  "The entries of `menu`, in order."
  [menu]
  (mapcat :entries (:sections menu)))

(defn entry-for-key
  "The entry of `menu` that `key` chooses, if any."
  [menu key]
  (first (filter #(some #{key} (:keys %)) (entries menu))))
