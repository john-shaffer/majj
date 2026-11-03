(ns majj.test-runner
  "Runs the .cljc tests on the JVM, to keep the code shared with a future
  Clojure CLI working there."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :as test]))

(defn- test-namespaces []
  (for [file (file-seq (io/file "test"))
        :let [path (str (.relativize (.toPath (io/file "test")) (.toPath file)))]
        :when (str/ends-with? path "_test.cljc")]
    (-> path
        (str/replace #"\.cljc$" "")
        (str/replace "/" ".")
        (str/replace "_" "-")
        symbol)))

(defn -main []
  (let [namespaces (sort (test-namespaces))]
    (apply require namespaces)
    (let [{:keys [error fail]} (apply test/run-tests namespaces)]
      (shutdown-agents)
      (System/exit (if (zero? (+ error fail)) 0 1)))))
