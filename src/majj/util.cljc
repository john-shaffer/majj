(ns majj.util
  "Small helpers that behave the same in Clojure and ClojureScript."
  (:require
   [clojure.string :as str]))

(defn find-index
  "The index of the first item in `coll` matching `pred`, or -1."
  [pred coll]
  (or (first (keep-indexed #(when (pred %2) %1) coll)) -1))

(defn index-of
  "The index of the first item in `coll` equal to `x`, or -1."
  [coll x]
  (find-index #(= x %) coll))

(defn lines
  "`s` split at newlines, keeping a trailing empty line as JS's split does."
  [s]
  (str/split s #"\n" -1))

(defn pad-end [s width]
  (let [s (str s)]
    (str s (str/join (repeat (- width (count s)) " ")))))

(defn pad-start-with [s width pad]
  (let [s (str s)]
    (str (str/join (repeat (- width (count s)) pad)) s)))

(defn pad-start [s width]
  (pad-start-with s width " "))

(defn parse-int [s]
  #?(:clj (Long/parseLong s)
     :cljs (js/parseInt s 10)))

(defn- json-char [c]
  (case c
    \" "\\\""
    \\ "\\\\"
    \backspace "\\b"
    \formfeed "\\f"
    \newline "\\n"
    \return "\\r"
    \tab "\\t"
    (let [code #?(:clj (int c) :cljs (.charCodeAt c 0))]
      (if (< code 0x20)
        (str "\\u" (pad-start-with #?(:clj (Integer/toHexString code)
                                      :cljs (.toString code 16))
                                   4 "0"))
        (str c)))))

(defn json-str
  "`x`, a string or a sequence of strings, as JSON, which is also how TOML
  writes it for jj's `--config`."
  [x]
  (if (string? x)
    (str "\"" (str/join (map json-char x)) "\"")
    (str "[" (str/join "," (map json-str x)) "]")))
