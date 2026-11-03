(ns majj.ansi
  "jj renders its own colors (honoring the user's color config), so instead of
  re-implementing jj's templates we ask for `--color always` and turn the ANSI
  escapes into plain text plus style spans that the editor can decorate.

  A style is a map with any of :bg, :bold, :dim, :fg, :italic, and :underline.
  A color is {:kind :ansi :index 0-15}, resolved against the theme's terminal
  colors, or {:kind :rgb :r :g :b}.

  Styled text is a map of :lines, a vector of strings, and :spans, each a map
  of :line, :start, :end, and :style. It's built up with a builder, a map of
  the same keys whose last line is the one text is appended to."
  (:require
   [clojure.string :as str]))

;; CSI sequences (SGR when the final byte is "m"), OSC sequences (e.g.
;; hyperlinks) and other two-byte escapes.
(def ^:private escape
  "\u001b(?:\\[([0-9;:?]*)([@-~])|\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|[@-Z\\\\-_])")

(def ^:private escape-re (re-pattern escape))

;; An escape, or else a run of text up to the next one.
(def ^:private token-re (re-pattern (str escape "|[^\u001b]+|\u001b")))

(defn strip-ansi [text]
  (str/replace text escape-re ""))

(defn- ansi [index]
  {:kind :ansi :index index})

(defn color-256 [n]
  (cond
    (< n 16) (ansi n)
    (< n 232) (let [levels [0 95 135 175 215 255]
                    i (- n 16)]
                {:kind :rgb
                 :r (levels (quot i 36))
                 :g (levels (mod (quot i 6) 6))
                 :b (levels (mod i 6))})
    :else (let [gray (+ 8 (* 10 (- n 232)))]
            {:kind :rgb :r gray :g gray :b gray})))

(defn- parse-int [s]
  #?(:clj (Long/parseLong s)
     :cljs (js/parseInt s 10)))

(defn apply-sgr
  "`style` with the SGR parameters `params` (e.g. \"1;38;5;3\") applied."
  [style params]
  (let [codes (if (= "" params)
                [0]
                (mapv #(if (= "" %) 0 (parse-int %))
                      (str/split params #"[;:]" -1)))
        n (count codes)]
    (loop [style style
           i 0]
      (if (>= i n)
        style
        (let [c (codes i)]
          (cond
            (= c 0) (recur {} (inc i))
            (= c 1) (recur (assoc style :bold true) (inc i))
            (= c 2) (recur (assoc style :dim true) (inc i))
            (= c 3) (recur (assoc style :italic true) (inc i))
            (= c 4) (recur (assoc style :underline true) (inc i))
            (= c 22) (recur (dissoc style :bold :dim) (inc i))
            (= c 23) (recur (dissoc style :italic) (inc i))
            (= c 24) (recur (dissoc style :underline) (inc i))
            (<= 30 c 37) (recur (assoc style :fg (ansi (- c 30))) (inc i))
            (<= 90 c 97) (recur (assoc style :fg (ansi (+ (- c 90) 8))) (inc i))
            (= c 39) (recur (dissoc style :fg) (inc i))
            (<= 40 c 47) (recur (assoc style :bg (ansi (- c 40))) (inc i))
            (<= 100 c 107) (recur (assoc style :bg (ansi (+ (- c 100) 8))) (inc i))
            (= c 49) (recur (dissoc style :bg) (inc i))
            (or (= c 38) (= c 48))
            (let [k (if (= c 38) :fg :bg)
                  mode (get codes (inc i))]
              (cond
                (and (= 5 mode) (< (+ i 2) n))
                (recur (assoc style k (color-256 (codes (+ i 2)))) (+ i 3))

                (and (= 2 mode) (< (+ i 4) n))
                (recur (assoc style k {:kind :rgb
                                       :r (codes (+ i 2))
                                       :g (codes (+ i 3))
                                       :b (codes (+ i 4))})
                       (+ i 5))

                :else (recur style (inc i))))
            :else (recur style (inc i))))))))

(def builder
  "An empty builder."
  {:lines [""] :spans []})

(defn line
  "The index of the line that text is appended to."
  [b]
  (dec (count (:lines b))))

(defn newline* [b]
  (update b :lines conj ""))

(defn- append-part [b part style]
  (if (= "" part)
    b
    (let [i (line b)
          start (count (get-in b [:lines i]))
          b (update-in b [:lines i] str part)]
      (if (empty? style)
        b
        (update b :spans conj {:line i
                               :start start
                               :end (+ start (count part))
                               :style style})))))

(defn append
  "Appends `text`, which may span lines, in `style`."
  ([b text] (append b text {}))
  ([b text style]
   (let [parts (str/split (str/replace text "\r" "") #"\n" -1)]
     (reduce (fn [b part] (append-part (newline* b) part style))
             (append-part b (first parts) style)
             (rest parts)))))

(defn- escape? [token]
  (and (str/starts-with? token "\u001b") (not= "\u001b" token)))

(defn append-ansi
  "Appends text with ANSI escapes, passing each style through `f` first."
  ([b text] (append-ansi b text identity))
  ([b text f]
   (loop [b b
          style {}
          [[token params final] & more] (re-seq token-re text)]
     (cond
       (nil? token) b
       (not (escape? token)) (recur (append b token (f style)) style more)
       (= "m" final) (recur b (apply-sgr style params) more)
       :else (recur b style more)))))

(defn- trim-end [b]
  (update b :lines
          (fn [lines]
            (loop [lines lines]
              (if (and (> (count lines) 1) (= "" (peek lines)))
                (recur (pop lines))
                lines)))))

(defn separate
  "Ends the current block with exactly one blank line before whatever is
  appended next."
  [b]
  (update (trim-end b) :lines conj "" ""))

(defn build
  "The styled text in `b`, without trailing blank lines."
  [b]
  (trim-end b))
