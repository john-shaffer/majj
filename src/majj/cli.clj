(ns majj.cli
  "majj in the terminal."
  (:require
   [clojure.string :as str]
   [majj.cli.jj :as jj]
   [majj.cli.render :as render]
   [majj.cli.status :as cli-status]
   [majj.error :as error]
   [majj.status :as status])
  (:gen-class))

(def ^:private usage
  "Usage: majj [status]

With no command, opens the status view. `majj status` prints it instead.")

(defn- print-status [dir]
  (let [root (jj/find-root dir)
        {:keys [text]} (status/format-status (cli-status/fetch-status-data root))]
    (println (if (some-> (System/console) .isTerminal)
               (render/styled-text text)
               (str/join "\n" (:lines text))))))

(defn -main [& args]
  (let [dir (System/getProperty "user.dir")
        status (try
                 (case (vec args)
                   (["-h"] ["--help"]) (do (println usage) 0)
                   ["status"] (do (print-status dir) 0)
                   (do (binding [*out* *err*] (println usage)) 2))
                 (catch Exception e
                   (binding [*out* *err*]
                     (println (str "majj: " (error/message e))))
                   1))]
    (flush)
    (shutdown-agents)
    (System/exit status)))
