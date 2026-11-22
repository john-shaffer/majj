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

(deftest finally-rejects-with-the-error-of-the-body
  (async done
    (-> (async/finally (p/rejected (ex-info "body" {})) #(p/delay 10))
        ;; No p/then before the p/catch: promesa's then would unwrap a
        ;; promise given as the reason.
        (p/catch #(is (= "body" (ex-message %))))
        (p/finally (fn [_ _] (done))))))
