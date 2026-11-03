(ns majj.editor-helper
  "jj's editor (ui.editor) while majj edits a description. It hands the file
  to the extension over MAJJ_EDITOR_SOCKET and exits once editing is done: 0
  to let jj use the saved file, or 1 to make jj abort."
  (:require
   ["net" :as net]
   [clojure.string :as str]))

(defn main [& _]
  (let [argv js/process.argv
        file (aget argv (dec (.-length argv)))
        reply (atom "")
        ^js socket (net/connect (.. js/process -env -MAJJ_EDITOR_SOCKET))]
    (.once socket "connect" #(.write socket (str file "\n")))
    (.setEncoding socket "utf8")
    (.on socket "data" #(swap! reply str %))
    (.on socket "close" #(js/process.exit (if (= "finish" (str/trim @reply)) 0 1)))
    (.on socket "error" #(js/process.exit 1))))
