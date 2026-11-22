(ns majj.async
  (:require
   [promesa.core :as p]))

(defn finally
  "Like JS's Promise.prototype.finally: calls `cleanup` once `promise`
  completes, waits for the promise it returns, if any, and then completes as
  `promise` did, unless cleanup failed. promesa's own `finally` doesn't wait
  for cleanup. This avoids `p/handle`, which in promesa 12's ClojureScript
  rejects with its callback's return value when `promise` rejects."
  [promise cleanup]
  (p/let [outcome (-> (p/then promise (fn [value] {:value value}))
                      (p/catch (fn [error] {:error error})))
          _ (cleanup)]
    (if (contains? outcome :error)
      (p/rejected (:error outcome))
      (:value outcome))))
