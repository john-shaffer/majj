(ns majj.error
  "Errors from jj, and how majj shows them."
  (:require
   [majj.ansi :as ansi]))

(def ^:private error-style {:bold true :fg {:kind :ansi :index 1}})

(defn jj-error
  "An error for jj's error `output`, as jj printed it, possibly with color
  escapes."
  [output]
  (ex-info (ansi/strip-ansi output) {:output output :type ::jj-error}))

(defn jj-error? [e]
  (= ::jj-error (:type (ex-data e))))

(defn message
  "The message to show for `e`."
  [e]
  (or (ex-message e) (str e)))

(defn- error-string
  "`e` as JS's String(e) would show it, but with just the message of an
  ex-info, whose string is its data."
  [e]
  (if (ex-data e) (ex-message e) (str e)))

(defn append-error [b e]
  (-> b
      (ansi/append "jj failed:" error-style)
      ansi/newline*
      (as-> b (if (jj-error? e)
                (ansi/append-ansi b (:output (ex-data e)))
                (ansi/append b (error-string e))))))
