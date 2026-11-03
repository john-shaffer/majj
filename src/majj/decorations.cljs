(ns majj.decorations
  "Paints styled text's spans onto editors, sharing one decoration type per
  distinct style."
  (:require
   ["vscode" :as vscode]))

(def ^:private ansi-names ["Black" "Red" "Green" "Yellow" "Blue" "Magenta" "Cyan" "White"])

(defn- css-color [{:keys [b g index kind r]}]
  (if (= :rgb kind)
    (str "rgb(" r ", " g ", " b ")")
    (vscode/ThemeColor. (str (if (< index 8) "terminal.ansi" "terminal.ansiBright")
                             (ansi-names (mod index 8))))))

(defn- decoration-options [{:keys [bg bold dim fg italic underline]}]
  (clj->js
    (cond-> {:rangeBehavior (.-ClosedClosed vscode/DecorationRangeBehavior)}
      bg (assoc :backgroundColor (css-color bg))
      bold (assoc :fontWeight "bold")
      dim (assoc :opacity "0.6")
      fg (assoc :color (css-color fg))
      italic (assoc :fontStyle "italic")
      underline (assoc :textDecoration "underline"))))

(defn decorator
  "A decorator: an atom of decoration types by style."
  []
  (atom {}))

(defn apply! [decorator ^js editor {:keys [spans]}]
  (let [ranges (reduce (fn [ranges {:keys [end line start style]}]
                         (update ranges style (fnil conj []) (vscode/Range. line start line end)))
                       {}
                       spans)]
    (doseq [style (keys ranges)
            :when (not (contains? @decorator style))]
      (swap! decorator assoc style (.createTextEditorDecorationType vscode/window
                                                                    (decoration-options style))))
    ;; Styles from a previous render that no longer occur must be cleared too.
    (doseq [[style type] @decorator]
      (.setDecorations editor type (into-array (get ranges style []))))))

(defn dispose! [decorator]
  (doseq [type (vals @decorator)]
    (.dispose ^js type))
  (reset! decorator {}))
