(ns majj.integration.suite
  "The entry point that VS Code's extension host runs the tests with."
  (:require
   [majj.integration.grammar]
   [majj.integration.harness :as harness]
   [majj.integration.status]))

(defn run []
  (harness/run-tests))
