(ns majj.cli.render
  "Turns majj.ansi styled text back into terminal escapes."
  (:require
   [clojure.string :as str]))

(defn- color-codes [{:keys [b g index kind r]} base bright-base rgb-code]
  (if (= :ansi kind)
    [(if (< index 8) (+ base index) (+ bright-base (- index 8)))]
    [rgb-code 2 r g b]))

(defn sgr
  "The escape that sets `style`, after resetting any other."
  [{:keys [bg bold dim fg italic reverse underline]}]
  (str "\u001b["
       (str/join ";" (cond-> [0]
                       bold (conj 1)
                       dim (conj 2)
                       italic (conj 3)
                       underline (conj 4)
                       reverse (conj 7)
                       fg (into (color-codes fg 30 90 38))
                       bg (into (color-codes bg 40 100 48))))
       "m"))

(defn styled-line
  "`line` with escapes for the styles of `spans`, its spans in majj.ansi
  styled text, cut off after `width` characters, and with `extra` merged
  into every style, e.g. to highlight the line."
  [^String line spans width extra]
  (let [n (min width (count line))
        ;; The style of each character, by position.
        styles (reduce (fn [styles {:keys [end start style]}]
                         (reduce #(assoc %1 %2 (merge (get %1 %2) style))
                                 styles
                                 (range start (min end n))))
                       (vec (repeat n nil))
                       spans)]
    (loop [out (StringBuilder.)
           j 0
           current ::none]
      (if (>= j n)
        (str out (sgr (if (seq extra) extra {})))
        (let [style (merge (get styles j) extra)]
          (when (not= style current)
            (.append out (sgr style)))
          (.append out (.charAt line j))
          (recur out (inc j) style))))))

(defn styled-text
  "All of styled `text` with escapes for its styles."
  [{:keys [lines spans]}]
  (let [by-line (group-by :line spans)]
    (str/join "\n" (map-indexed (fn [i line]
                                  (styled-line line (by-line i) Integer/MAX_VALUE {}))
                                lines))))
