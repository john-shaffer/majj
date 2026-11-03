(ns majj.cli.terminal
  "The terminal: raw mode, keys, and drawing.

  A terminal is a map of :in, the input stream keys are read from, :out, a
  PrintStream, and :tty?, whether they're a terminal. Without one, as in
  tests, keys come from stdin and nothing is drawn until the end."
  (:require
   [clojure.string :as str])
  (:import
   (java.io File FileDescriptor FileInputStream FileOutputStream InputStream PrintStream)
   (java.lang ProcessBuilder$Redirect)))

(defn- stty
  "Runs stty with `args` on the terminal, returning its output."
  [& args]
  (let [process (-> (ProcessBuilder. ^java.util.List (into ["stty"] args))
                    (.redirectInput (File. "/dev/tty"))
                    (.redirectError ProcessBuilder$Redirect/INHERIT)
                    .start)
        out (slurp (.getInputStream process))]
    (.waitFor process)
    (str/trim out)))

(defn- env-int [name default]
  (or (some-> (System/getenv name) parse-long) default))

(defn size
  "The terminal's size as [rows columns]."
  [{:keys [tty?]}]
  (or (when tty?
        (let [[rows cols] (map parse-long (str/split (stty "size") #"\s+"))]
          (when (and rows cols (pos? rows) (pos? cols))
            [rows cols])))
      [(env-int "LINES" 24) (env-int "COLUMNS" 80)]))

(defn- interactive? []
  (boolean (some-> (System/console) .isTerminal)))

(defn open
  "The terminal, in raw mode on the alternate screen if it is one."
  []
  (let [tty? (interactive?)
        out (PrintStream. (FileOutputStream. FileDescriptor/out) false "UTF-8")
        terminal {:in System/in
                  :out out
                  :saved (when tty? (stty "-g"))
                  :tty? tty?}]
    (when tty?
      (stty "raw" "-echo")
      ;; The alternate screen, without a cursor, since the view highlights
      ;; its line instead.
      (.print out "\u001b[?1049h\u001b[?25l")
      (.flush out))
    terminal))

(defn suspend!
  "Gives the terminal back to the shell, as before `open`."
  [{:keys [out saved tty?]}]
  (when tty?
    (.print ^PrintStream out "\u001b[?25h\u001b[?1049l")
    (.flush ^PrintStream out)
    (stty saved)))

(defn resume!
  "Takes the terminal back after `suspend!`."
  [{:keys [out tty?]}]
  (when tty?
    (stty "raw" "-echo")
    (.print ^PrintStream out "\u001b[?1049h\u001b[?25l")
    (.flush ^PrintStream out)))

(defn close! [terminal]
  (suspend! terminal))

(defn with-suspended
  "Calls `f` with the terminal given back to the shell, for a program that
  uses it, such as an editor."
  [terminal f]
  (suspend! terminal)
  (try
    (f)
    (finally
      (resume! terminal))))

(def ^:private csi-keys
  {"A" "up" "B" "down" "C" "right" "D" "left" "F" "end" "H" "home"
   "1~" "home" "3~" "delete" "4~" "end" "5~" "pageup" "6~" "pagedown"
   "7~" "home" "8~" "end" "Z" "shift+tab"})

(def ^:private control-keys
  {0 "ctrl+space" 8 "backspace" 9 "tab" 10 "enter" 13 "enter" 27 "escape"
   32 "space" 127 "backspace"})

(defn- utf-8-length [b]
  (cond
    (< b 0x80) 1
    (= (bit-and b 0xe0) 0xc0) 2
    (= (bit-and b 0xf0) 0xe0) 3
    :else 4))

(defn- read-char
  "The character starting with byte `b`."
  [^InputStream in b]
  (let [n (utf-8-length b)
        bytes (byte-array n)]
    (aset-byte bytes 0 (unchecked-byte b))
    (dotimes [i (dec n)]
      (aset-byte bytes (inc i) (unchecked-byte (.read in))))
    (String. bytes "UTF-8")))

(defn- pending?
  "Whether more input follows soon, as the rest of an escape sequence does."
  [^InputStream in]
  (or (pos? (.available in))
      (do (Thread/sleep 25)
          (pos? (.available in)))))

(defn- read-csi
  "The key for a CSI sequence, after its ESC [."
  [^InputStream in]
  (loop [s ""]
    (let [b (.read in)]
      (cond
        (neg? b) "escape"
        ;; A final byte ends the sequence.
        (<= 0x40 b 0x7e) (get csi-keys (str s (char b)) "unknown")
        :else (recur (str s (char b)))))))

(defn- key-for-byte [^InputStream in b]
  (cond
    (contains? control-keys b) (control-keys b)
    (< b 32) (str "ctrl+" (char (+ b 96)))
    :else (read-char in b)))

(defn read-key
  "The next key pressed, as a name like those in VS Code keybindings: a
  printable character itself, or e.g. \"enter\", \"ctrl+z\", or \"alt+v\".
  Returns nil at the end of the input."
  [{:keys [^InputStream in]}]
  (let [b (.read in)]
    (cond
      (neg? b) nil
      (and (= 27 b) (pending? in))
      (let [b2 (.read in)]
        (case (char b2)
          (\[ \O) (read-csi in)
          (str "alt+" (key-for-byte in b2))))
      :else (key-for-byte in b))))

(defn draw!
  "Draws `lines`, already styled and cut to fit, as the whole screen."
  [{:keys [^PrintStream out tty?]} lines]
  (when tty?
    (let [sb (StringBuilder. "\u001b[H")]
      (doseq [[i line] (map-indexed vector lines)]
        (when (pos? i) (.append sb "\r\n"))
        (.append sb ^String line)
        (.append sb "\u001b[K"))
      (.append sb "\u001b[J")
      (.print out (str sb))
      (.flush out))))
