(ns majj.new-options
  "The arguments the jj new menu builds up before running `jj new`.

  A revision is a revset chosen in the menu, with a short label to show for
  it: a map of :revset and :label.

  The options are a map of:
  - :after, revisions to insert the new change after (`-A`).
  - :before, revisions to insert the new change before (`-B`).
  - :edit?, whether to edit the new change; false passes `--no-edit`.
  - :ignore-immutable?, whether to pass `--ignore-immutable`.
  - :message, if any.
  - :parents, revisions.
  - :parents-default?, whether the parents are still the starting point,
    which the first pick replaces.")

(defn default-options [parent]
  {:after []
   :before []
   :edit? true
   :ignore-immutable? false
   :parents [parent]
   :parents-default? true})

(defn toggle-revision
  "`revisions` without `revision` if it has it, or else with it added."
  [revisions revision]
  (if (some #(= (:revset revision) (:revset %)) revisions)
    (filterv #(not= (:revset revision) (:revset %)) revisions)
    (conj revisions revision)))

(defn toggle-parent
  "Toggles `revision` as a parent, except that it replaces the default
  parent."
  [options revision]
  (assoc options
         :parents (if (:parents-default? options)
                    [revision]
                    (toggle-revision (:parents options) revision))
         :parents-default? false))

(defn parents-unused?
  "Whether the parents are left out of the command: jj new doesn't take them
  along with `-A` or `-B`, so the default parent gives way to those."
  [{:keys [after before parents-default?]}]
  (boolean (and parents-default? (or (seq after) (seq before)))))

(defn new-args [{:keys [after before edit? ignore-immutable? message parents] :as options}]
  (cond-> ["new"]
    (some? message) (conj "-m" message)
    (not edit?) (conj "--no-edit")
    ignore-immutable? (conj "--ignore-immutable")
    true (into (mapcat #(vector "-A" (:revset %))) after)
    true (into (mapcat #(vector "-B" (:revset %))) before)
    (not (parents-unused? options)) (into (cons "--" (map :revset parents)))))
