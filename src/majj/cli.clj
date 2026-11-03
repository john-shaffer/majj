(ns majj.cli
  "majj in the terminal."
  (:require
   [clojure.string :as str]
   [majj.cli.app :as app]
   [majj.cli.editor :as editor]
   [majj.cli.jj :as jj]
   [majj.cli.render :as render]
   [majj.cli.status :as cli-status]
   [majj.cli.terminal :as terminal]
   [majj.error :as error]
   [majj.status :as status])
  (:gen-class))

(def ^:private usage
  "Usage: majj [status]

With no command, opens the status view: press ? in it for help. `majj
status` prints it instead.

Without a terminal, majj reads keys from stdin and prints the screen once
they run out.")

(defn- print-status [dir]
  (let [root (jj/find-root dir)
        {:keys [text]} (status/format-status (cli-status/fetch-status-data root))]
    (println (if (some-> (System/console) .isTerminal)
               (render/styled-text text)
               (str/join "\n" (:lines text))))))

(defn- run-interactive [dir]
  (let [root (try (jj/find-root dir) (catch Exception _ dir))
        terminal (terminal/open)
        tty? (:tty? terminal)]
    (try
      (loop [app (app/start root terminal)]
        (let [size (terminal/size terminal)
              [app lines] (app/frame (assoc app :size size) size tty?)
              _ (terminal/draw! terminal lines)
              key (when-not (:quit? app) (terminal/read-key terminal))]
          (cond
            key (recur (app/handle-key app key))
            ;; Without a terminal, the screen is only shown at the end.
            (not tty?) (println (str/trimr (str/join "\n" lines))))))
      (finally
        (terminal/close! terminal)))))

(defn -main [& args]
  (let [dir (System/getProperty "user.dir")
        status (try
                 (cond
                   (= editor/helper-flag (first args)) (editor/helper-main (last args))
                   (empty? args) (do (run-interactive dir) 0)
                   (#{["-h"] ["--help"]} (vec args)) (do (println usage) 0)
                   (= ["status"] args) (do (print-status dir) 0)
                   :else (do (binding [*out* *err*] (println usage)) 2))
                 (catch Exception e
                   (binding [*out* *err*]
                     (println (str "majj: " (error/message e))))
                   1))]
    (flush)
    (shutdown-agents)
    (System/exit status)))
