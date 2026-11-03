(ns majj.integration.harness
  "Assertions and helpers for the tests that run in VS Code's extension
  host, on the scratch jj repo at MAJJ_TEST_REPO. The suite is small enough
  that it doesn't need a test framework."
  (:require
   ["child_process" :as child-process]
   ["fs" :as fs]
   ["path" :as path]
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.async :as async]
   [majj.util :as util]
   [promesa.core :as p]))

(defn fail [message]
  (throw (js/Error. message)))

(defn is=
  ([expected actual] (is= expected actual nil))
  ([expected actual message]
   (when-not (= expected actual)
     (fail (str (when message (str message "\n"))
                "expected: " (pr-str expected) "\n"
                "  actual: " (pr-str actual))))))

(defn not=*
  [unexpected actual]
  (when (= unexpected actual)
    (fail (str "expected anything but " (pr-str unexpected)))))

(defn ok
  ([x] (ok x "expected a truthy value"))
  ([x message]
   (when-not x
     (fail message))))

(defn matches
  "Asserts that `re` matches `s`."
  [re s]
  (when-not (re-find re s)
    (fail (str "expected a match for " re " in:\n" s))))

(defn no-match [re s]
  (when (re-find re s)
    (fail (str "expected no match for " re " in:\n" s))))

(def repo
  (delay (fs/realpathSync (.. js/process -env -MAJJ_TEST_REPO))))

(defn jj
  "Runs jj in the test repo, returning its output."
  [& args]
  (child-process/execFileSync "jj" (clj->js (cons "--no-pager" args))
                              #js {:cwd @repo :encoding "utf8"}))

(defn jj-trim [& args]
  (str/trim (apply jj args)))

(defn saved-op
  "The current jj operation, to restore after a test."
  []
  (jj-trim "op" "log" "--no-graph" "-n" "1" "-T" "id"))

(defn status-text []
  (or (some-> (first (filter #(and (= "majj" (.. ^js % -uri -scheme))
                                   (= @repo (.. ^js % -uri -query)))
                             (.-textDocuments vscode/workspace)))
              .getText)
      ""))

(defn status-lines []
  (util/lines (status-text)))

(defn text-lines [^js doc]
  (util/lines (.getText doc)))

(defn graph-line
  "The index of the first line of the change graph containing `s`, in
  `lines`."
  [lines s]
  (let [start (util/index-of lines "Changes:")]
    (util/find-index identity
                     (map-indexed (fn [i line] (and (> i start) (str/includes? line s)))
                                  lines))))

(defn changes-section
  "The lines of the status view's change graph, starting with its header."
  []
  (let [lines (status-lines)
        start (util/find-index #(str/starts-with? % "Changes:") lines)]
    (when-not (neg? start)
      (subvec lines start))))

(defn sleep [ms]
  (p/delay ms))

(defn wait-for
  "Resolves once `condition` holds, failing after `timeout-ms`."
  ([what condition] (wait-for what condition 10000))
  ([what condition timeout-ms]
   (let [deadline (+ (js/Date.now) timeout-ms)]
     (p/loop []
       (cond
         (condition) nil
         (> (js/Date.now) deadline) (fail (str "timed out waiting for " what ". Status view:\n"
                                               (status-text)))
         :else (p/do (sleep 100) (p/recur)))))))

(defn set-config
  "Sets the majj setting `k`, or with nil, resets it."
  [k v]
  (.update (.getConfiguration vscode/workspace "majj") k (if (nil? v) js/undefined v)
           (.-Global vscode/ConfigurationTarget)))

(defn command [name]
  (.executeCommand vscode/commands name))

(defn ^js active-editor []
  (.-activeTextEditor vscode/window))

(defn ^js api []
  (.-exports (.getExtension vscode/extensions "jdsha.majj")))

(defonce ^:private tests (atom []))

(defn deftest*
  "Adds a test, a function that may return a promise, to the suite."
  [name f]
  (swap! tests conj [name f]))

(defn run-tests
  "Runs the tests in the order they were added, rejecting if any fail."
  []
  (p/let [failed (letfn [(run [[[name f] & more] failed]
                           (if (nil? name)
                             failed
                             (p/let [ok? (-> (p/do (f) true)
                                             (p/catch (fn [e]
                                                        (js/console.error (str "  ✗ " name "\n"
                                                                               (or (.-stack e) e)))
                                                        false)))]
                               (when ok? (js/console.log (str "  ✓ " name)))
                               (run more (if ok? failed (inc failed))))))]
                   (run @tests 0))]
    (js/console.log (str (- (count @tests) failed) " passed, " failed " failed"))
    (when (pos? failed)
      (fail (str failed " test(s) failed")))))

(defn select!
  "Selects lines `start` to `end` in `editor`, or the active editor."
  ([line] (select! (active-editor) line line))
  ([^js editor line] (select! editor line line))
  ([^js editor start end]
   (set! (.-selection editor) (vscode/Selection. start 0 end 0))))

(defn line-index
  "The index of `line` in the active editor's text, or -1."
  [line]
  (util/index-of (text-lines (.-document (active-editor))) line))

(defn active-language []
  (some-> (active-editor) .-document .-languageId))

(defn insert-at-start!
  "Inserts `text` at the start of the active editor."
  [text]
  (.edit (active-editor) #(.insert ^js % (vscode/Position. 0 0) text)))

(defn try-finally
  "Runs `body`, a function returning a promise, then `cleanup`, whether it
  succeeded or not."
  [body cleanup]
  (async/finally (p/do (body)) cleanup))

(defn repo-path [& parts]
  (apply path/join @repo parts))

(defn write-file [rel-path content]
  (fs/writeFileSync (repo-path rel-path) content))

(defn read-file [rel-path]
  (fs/readFileSync (repo-path rel-path) "utf8"))

(defn includes? [s]
  (str/includes? (status-text) s))
