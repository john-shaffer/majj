(ns majj.new-options-test
  (:require
   [clojure.test :refer [deftest is]]
   [majj.new-options :as new-options]))

(def ^:private point {:label "kmsumtwq" :revset "kmsumtwq"})
(def ^:private main {:label "main" :revset "main"})
(def ^:private other {:label "rlprsrnn" :revset "rlprsrnn"})

(deftest the-first-parent-picked-replaces-the-default-and-later-picks-toggle
  (let [options (new-options/toggle-parent (new-options/default-options point) main)
        _ (is (= [main] (:parents options)))
        options (new-options/toggle-parent options point)
        _ (is (= [main point] (:parents options)))
        options (new-options/toggle-parent options main)]
    (is (= [point] (:parents options)))))

(deftest new-args-passes-parents-after-dashes-and-leaves-the-default-out-with-a-or-b
  (let [options (new-options/default-options point)]
    (is (= ["new" "--" "kmsumtwq"] (new-options/new-args options)))
    (is (= ["new" "-m" "-x" "--no-edit" "--" "kmsumtwq"]
           (new-options/new-args (assoc options :edit? false :message "-x"))))
    (is (= ["new" "-A" "main" "-B" "rlprsrnn"]
           (new-options/new-args (assoc options :after [main] :before [other]))))
    (is (= ["new" "-A" "rlprsrnn" "--" "main"]
           (new-options/new-args (assoc (new-options/toggle-parent options main)
                                        :after [other]))))))
