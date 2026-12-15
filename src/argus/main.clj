(ns argus.main
  (:gen-class)
  (:require [argus.capture :as capture]
            [argus.decision :as decision]
            [argus.media :as media]
            [argus.store :as store]
            [argus.web :as web]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.pprint :as pprint])
  (:import [java.nio.channels FileChannel OverlappingFileLockException]
           [java.nio.file Files StandardOpenOption]
           [java.nio.file.attribute PosixFilePermissions]))

(defn app-home []
  (io/file (or (System/getenv "ARGUS_HOME")
               (if capture/windows?
                 (io/file (or (System/getenv "LOCALAPPDATA") (System/getProperty "user.home")) "ArgusAcademy")
                 (io/file (or (System/getenv "XDG_DATA_HOME")
                              (io/file (System/getProperty "user.home") ".local" "share"))
                          "argus-academy")))))

(defn defaults [home]
  {:port 4455
   :password ""
   :review-port 8765
   :obs-scene "Argus Academy"
   :obs-source "SMITE 2 Window"
   :obs-command (if capture/windows?
                  [(str (io/file (or (System/getenv "ProgramFiles") "C:/Program Files")
                                 "obs-studio" "bin" "64bit" "obs64.exe")) "--minimize-to-tray"]
                  ["obs" "--minimize-to-tray"])
   :game-process-pattern "(?i)(?:^|[/\\\\])smite(?:2|-win64-shipping|2-win64-shipping)\\.exe$"
   :recordings (str (io/file home "recordings"))
   :minimum-free-bytes (* 2 1024 1024 1024)
   :scan-fps 2
   :ffmpeg "ffmpeg"
   :ffprobe "ffprobe"
   :objective-respawn-seconds decision/objective-respawn-seconds
   :decision-concurrency 4
   :decision-max-requests 6000
   :tower-threshold decision/tower-threshold
   :decision-threshold 0.8
   :post-match-buffer-seconds 25
   :live-decisions false})

(defn load-config! [home config-file]
  (when-not (.exists config-file)
    (when (.createNewFile config-file)
      (when-not capture/windows?
        (Files/setPosixFilePermissions (.toPath config-file) (PosixFilePermissions/fromString "rw-------")))
      (spit config-file (with-out-str (pprint/pprint (defaults home))))))
  (let [config (merge (defaults home) (edn/read-string (slurp config-file)))
        timers (:objective-respawn-seconds config)]
    (when-not (nat-int? (:post-match-buffer-seconds config))
      (throw (ex-info "Set :post-match-buffer-seconds to a nonnegative whole number." {})))
    (when-not (and (number? (:tower-threshold config)) (<= 0 (:tower-threshold config) 1))
      (throw (ex-info "Set :tower-threshold between 0 and 1." {})))
    (when-not (and (map? timers) (every? pos-int? (vals timers)))
      (throw (ex-info "Set :objective-respawn-seconds to a map of positive whole seconds." {})))
    config))

(defn analysis-worker! [{:keys [db] :as app}]
  (future
    (while (not (.isInterrupted (Thread/currentThread)))
      (if-let [row (with-open [conn (store/connection db)]
                     (first (store/query conn "SELECT * FROM matches WHERE state='queued' ORDER BY created LIMIT 1")))]
        (media/analyze! app row)
        (Thread/sleep 500)))))

(defn browse! [port]
  (let [url (str "http://127.0.0.1:" port "/")
        command (if capture/windows?
                  ["rundll32.exe" "url.dll,FileProtocolHandler" url]
                  ["xdg-open" url])]
    (try
      (let [builder (ProcessBuilder. ^java.util.List command)]
        (.redirectOutput builder java.lang.ProcessBuilder$Redirect/DISCARD)
        (.redirectError builder java.lang.ProcessBuilder$Redirect/DISCARD)
        (.start builder))
      (catch java.io.IOException _ nil))))

(defn -main [& args]
  (System/setProperty "java.awt.headless" "true")
  (let [home (.getCanonicalFile (app-home))
        config-file (io/file home "config.edn")
        library (io/file home "library")]
    (.mkdirs home)
    (with-open [channel (FileChannel/open (.toPath (io/file home "instance.lock"))
                                         (into-array StandardOpenOption
                                                     [StandardOpenOption/CREATE StandardOpenOption/WRITE]))]
      (let [lock (try (.tryLock channel) (catch OverlappingFileLockException _ nil))
            config (assoc (load-config! home config-file)
                          :development-mode? (boolean (some #{"--dev"} args)))]
        (if-not lock
          (when-not (some #{"--background"} args) (browse! (:review-port config)))
          (with-open [_ lock]
            (.mkdirs library)
            (.mkdirs (io/file (:recordings config)))
            (let [app {:config config :config-path (str config-file) :library library
                       :db (str (io/file home "matches.sqlite"))
                       :status (atom {:state "starting" :message "Starting Argus Academy."})
                       :progress (atom nil)
                       :command (atom nil)}]
              (store/initialize! (:db app))
              (let [{:keys [port server executor]} (web/start-server! app (:review-port config))
                    watcher (capture/watcher! app)
                    analysis (analysis-worker! app)]
                (.addShutdownHook (Runtime/getRuntime)
                                  (Thread. (fn []
                                             (.stop server 1)
                                             (.shutdownNow executor)
                                             (future-cancel watcher)
                                             (future-cancel analysis))))
                (println (str "Argus Academy running at http://127.0.0.1:" port "/"))
                (when-not (some #{"--background"} args) (browse! port))
                @(promise)))))))))
