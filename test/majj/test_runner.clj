(ns majj.test-runner
  "Runs the JVM tests: the CLI's, and the .cljc tests, to keep the code
  shared with the CLI working there."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :as test]))

(defn- test-namespaces []
  (for [file (file-seq (io/file "test"))
        :let [path (str (.relativize (.toPath (io/file "test")) (.toPath file)))]
        :when (re-find #"_test\.cljc?$" path)]
    (-> path
        (str/replace #"\.cljc?$" "")
        (str/replace "/" ".")
        (str/replace "_" "-")
        symbol)))

(defn -main []
  (let [namespaces (sort (test-namespaces))]
    (apply require namespaces)
    (let [{:keys [error fail]} (apply test/run-tests namespaces)]
      (shutdown-agents)
      (System/exit (if (zero? (+ error fail)) 0 1)))))
