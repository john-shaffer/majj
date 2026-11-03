(ns majj.async-test
  (:require
   [clojure.test :refer [async deftest is]]
   [majj.async :as async]
   [promesa.core :as p]))

(deftest finally-waits-for-cleanup-and-keeps-the-result
  (async done
    (let [cleaned (atom false)]
      (-> (async/finally (p/resolved :value)
                         #(p/do (p/delay 10) (reset! cleaned true)))
          (p/then (fn [value]
                    (is (= :value value))
                    (is @cleaned)))
          (p/then #(async/finally (p/rejected (ex-info "body" {})) (constantly nil)))
          (p/catch #(is (= "body" (ex-message %))))
          (p/finally (fn [_ _] (done)))))))
