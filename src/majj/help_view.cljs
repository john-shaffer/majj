(ns majj.help-view
  "The help buffer, shown as the virtual document `majj:help.majj?<root>`,
  and jj's help for a command, as `majj:jj-help.majj?<root>#<command>`."
  (:require
   ["fs" :as fs]
   ["path" :as path]
   ["vscode" :as vscode]
   [clojure.string :as str]
   [majj.ansi :as ansi]
   [majj.error :as error]
   [majj.help :as help]
   [majj.jj :as jj]
   [majj.view :as view]
   [promesa.core :as p]))

(def help-path "help.majj")
(def jj-help-path "jj-help.majj")

(defn help-uri-for [root]
  (.from vscode/Uri #js {:path help-path :query root :scheme view/scheme}))

(defn jj-help-uri-for [root command]
  (.from vscode/Uri #js {:fragment command :path jj-help-path :query root :scheme view/scheme}))

(defn create-help
  "A help view, which shows the keybindings from `context`'s extension and
  the user's keybindings.json."
  [uri on-did-update ^js context]
  (view/create :help uri on-did-update
               :defaults (-> context .-extension .-packageJSON
                             (js->clj :keywordize-keys true)
                             (get-in [:contributes :keybindings] []))
               :keybindings-path (path/join (.. context -globalStorageUri -fsPath)
                                            ".." ".." "keybindings.json")))

;; Help doesn't depend on repository changes.
(defmethod view/configure :help [_])
(defmethod view/configure :jj-help [_])

(defmethod view/render :help [{:keys [defaults keybindings-path]}]
  (-> (p/let [jsonc (.readFile fs/promises keybindings-path "utf8")]
        (help/parse-keybindings-json jsonc))
      ;; No user keybindings.json; render with defaults.
      (p/catch (constantly []))
      (p/then #(help/render-help defaults %))))

(defmethod view/render :jj-help [{:keys [root uri]}]
  (-> (p/let [out (jj/run-jj root (into ["help"] (str/split (.-fragment ^js uri) #" "))
                             {:color? true})]
        (ansi/append-ansi ansi/builder out))
      (p/catch #(error/append-error ansi/builder %))
      (p/then ansi/build)))
