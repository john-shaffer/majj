(ns majj.async
  (:require
   [promesa.core :as p]))

(defn finally
  "Like JS's Promise.prototype.finally: calls `cleanup` once `promise`
  completes, waits for the promise it returns, if any, and then completes as
  `promise` did, unless cleanup failed. promesa's own `finally` doesn't wait
  for cleanup."
  [promise cleanup]
  (p/handle promise
            (fn [value error]
              (p/handle (p/do (cleanup))
                        (fn [_ cleanup-error]
                          (cond
                            cleanup-error (p/rejected cleanup-error)
                            error (p/rejected error)
                            :else value))))))
