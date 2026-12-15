(ns argus.capture
  (:require [argus.decision :as decision]
            [argus.media :as media]
            [argus.obs :as obs]
            [argus.store :as store]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io ByteArrayInputStream]
           [java.lang ProcessHandle]
           [java.time Instant]
           [java.util Base64 UUID]
           [javax.imageio ImageIO]))

(def windows? (str/starts-with? (System/getProperty "os.name") "Windows"))

(defn proc-values [pid file]
  (try
    (str/split (slurp (str "/proc/" pid "/" file)) #"\x00")
    (catch java.io.IOException _ [])))

(defn steam-game? [pid]
  (some #{"SteamAppId=2437170" "SteamGameId=2437170"} (proc-values pid "environ")))

(defn game-running? [config]
  (let [pattern (re-pattern (:game-process-pattern config))]
    (with-open [processes (ProcessHandle/allProcesses)]
      (boolean
       (some (fn [^ProcessHandle process]
               (let [info (.info process)
                     command (.orElse (.command info) "")
                     raw-args (.orElse (.arguments info) (make-array String 0))
                     candidates (cond
                                  windows? [command]
                                  (re-find #"(?i)/wine[^/]*$" command)
                                  (cons command (proc-values (.pid process) "cmdline"))
                                  :else (cons command raw-args))]
                 (and (some #(re-find pattern %) candidates)
                      (or windows? (steam-game? (.pid process))))))
             (iterator-seq (.iterator processes)))))))

(defn path [file]
  (.getCanonicalPath (io/file file)))

(defn recording-file [{:keys [capture_directory]}]
  (when capture_directory
    (let [videos (filter #(and (.isFile %) (str/ends-with? (str/lower-case (.getName %)) ".mkv"))
                         (.listFiles (io/file capture_directory)))]
      (when (= 1 (count videos)) (path (first videos))))))

(defn enough-space? [config]
  (let [directory (io/file (:recordings config))]
    (and (.isDirectory directory) (.canWrite directory)
         (>= (.getUsableSpace directory) (:minimum-free-bytes config)))))

(defn publish! [{:keys [status]} state message]
  (reset! status {:state state :message message}))

(defn start! [{:keys [config db] :as app} socket]
  (when-not (enough-space? config)
    (throw (ex-info "Recording folder is unwritable or below its free-space limit." {})))
  (when (:outputActive (obs/request! socket "GetRecordStatus"))
    (throw (ex-info "OBS is already recording. Stop that recording in OBS to enable automatic capture." {})))
  (let [scene (:obs-scene config)
        input (:obs-source config)
        items (:sceneItems (obs/request! socket "GetSceneItemList" {:sceneName scene}))]
    (when-not (and (= scene (:currentProgramSceneName (obs/request! socket "GetCurrentProgramScene")))
                   (some #(and (= input (:sourceName %)) (:sceneItemEnabled %)) items))
      (throw (ex-info "Select the dedicated Argus scene with an enabled game window source in OBS." {}))))
  (let [directory (io/file (:recordings config) (str (UUID/randomUUID)))]
    (when-not (.mkdir directory)
      (throw (ex-info "Could not create the match recording folder." {})))
    (let [id (store/create! db "starting" nil (path directory))]
      (try
        (obs/request! socket "SetRecordDirectory" {:recordDirectory (path directory)})
        (obs/request! socket "StartRecord")
        (store/state! db id "recording" nil)
        (publish! app "recording" "Recording this match.")
        (catch Exception e
          (when (:rejected (ex-data e))
            (store/state! db id "error" (ex-message e)))
          (throw e))))))

(defn finalize! [{:keys [db]} row partial?]
  (if-let [recording (recording-file row)]
    (store/attach! db (:id row) recording partial?)
    (store/state! db (:id row) "error" "No unique MKV recording was found. Check the OBS format and recording folder.")))

(defn owned-output? [socket row status]
  (let [elapsed (long (or (:outputDuration status) 0))
        approximate-start (- (System/currentTimeMillis) elapsed)
        created (.toEpochMilli (Instant/parse (:created row)))
        directory (:recordDirectory (obs/request! socket "GetRecordDirectory"))]
    (and directory (= (path directory) (:capture_directory row))
         (recording-file row)
         (<= (- created 2000) approximate-start (+ created 12000)))))

(defn reconcile! [{:keys [db] :as app} socket output stop? partial?]
  (when-let [row (first (store/capture-rows db))]
    (cond
      (not (:outputActive output))
      (do (finalize! app row true) :finished)

      (not (owned-output? socket row output))
      (do (publish! app "blocked" "Cannot verify ownership of the OBS recording. Check OBS and stop it there if needed.")
          :blocked)

      (or stop? (= "stopping" (:state row)))
      (do (store/state! db (:id row) "stopping" nil)
          (obs/request! socket "StopRecord")
          (finalize! app row partial?)
          :finished)

      :else
      (do (publish! app "recording" "Recording this match.") :recording))))

(defn screenshot! [socket source]
  (let [data (:imageData (obs/request! socket "GetSourceScreenshot"
                                     {:sourceName source :imageFormat "png" :imageWidth 1920}))
        payload (second (str/split (or data "") #"," 2))]
    (when payload
      (ImageIO/read (ByteArrayInputStream. (.decode (Base64/getDecoder) ^String payload))))))

(defn transition [{:keys [previous count armed?] :or {count 0 armed? true}} cue]
  {:previous cue
   :count (if (= previous cue) (inc count) 1)
   :armed? (or armed? (= cue :lobby))})

(defn end-trigger [previous cue elapsed buffer-seconds]
  (let [titan? (and (= :titan (:previous previous)) (#{:titan :end} cue))
        results? (and (= :end cue (:previous previous)) (>= (:count previous) 2))]
    (when (or titan? results?)
      (let [offset (if titan? (:offset previous) elapsed)]
        {:kind (if titan? "titan" "results") :offset_ms offset
         :stop_ms (+ offset (* 1000 buffer-seconds))}))))

(defn remaining-buffer [ending elapsed]
  (when ending (max 0 (- (:stop_ms ending) elapsed))))

(defn obs-running? []
  (with-open [processes (ProcessHandle/allProcesses)]
    (boolean
     (some (fn [^ProcessHandle process]
             (let [command (.orElse (.command (.info process)) "")]
               (re-find #"(?i)(?:^|[/\\])(?:obs|obs64\.exe)$" command)))
           (iterator-seq (.iterator processes))))))

(defn boot-obs! [config last-launch]
  (when (and (>= (- (System/currentTimeMillis) @last-launch) 15000)
             (not (obs-running?)))
    (reset! last-launch (System/currentTimeMillis))
    (let [args (:obs-command config)
          builder (ProcessBuilder. ^java.util.List args)
          executable (io/file (first args))]
      (when (and windows? (.isAbsolute executable))
        (.directory builder (.getParentFile executable)))
      (.redirectOutput builder java.lang.ProcessBuilder$Redirect/DISCARD)
      (.redirectError builder java.lang.ProcessBuilder$Redirect/DISCARD)
      (.start builder))))

(defn watcher! [{:keys [config db command] :as app}]
  (future
    (let [connection (atom nil)
          history (atom {:armed? true})
          last-launch (atom 0)
          last-process-check (atom 0)
          game? (atom false)]
      (while (not (.isInterrupted (Thread/currentThread)))
        (let [tick-start (System/currentTimeMillis)]
          (try
            (when (>= (- tick-start @last-process-check) 1000)
              (reset! last-process-check tick-start)
              (reset! game? (game-running? config)))
            (let [action (first (swap-vals! command (constantly nil)))
                  row (first (store/capture-rows db))
                  recovering? (some? row)
                  ending (store/capture-end row)]
              (cond
                (not (seq (:password config)))
                (publish! app "setup" "Set the OBS WebSocket password in config.edn and restart Argus.")

                (and action (not @game?) (not recovering?))
                (publish! app "idle" "Open SMITE 2 before starting a recording.")

                (or @game? recovering? action)
                (let [socket (or @connection
                                 (try (let [socket (obs/connect! config)]
                                        (reset! connection socket)
                                        socket)
                                      (catch Exception e
                                        (when @game? (boot-obs! config last-launch))
                                        (throw e))))
                      output (obs/request! socket "GetRecordStatus")
                      elapsed (long (or (:outputDuration output) 0))
                      remaining (remaining-buffer ending elapsed)
                      low-space? (and recovering? (not (enough-space? config)))
                      force-stop? (or (= action :stop) (not @game?) low-space?)
                      image (when (and (not ending) (not force-stop?) (or recovering? (not (:outputActive output))))
                              (try (screenshot! socket (:obs-source config))
                                   (catch clojure.lang.ExceptionInfo e
                                     (when-not (:rejected (ex-data e)) (throw e)))))
                      usable-frame? (and image (not (media/blank-frame? image)))
                      observation (when (and (:live-decisions config) usable-frame? (not= action :start))
                                    (try {:cue (decision/screen! image)}
                                         (catch Exception e {:error (ex-message e)})))
                      cue (:cue observation)
                      previous @history
                      {:keys [count armed?]} (swap! history #(assoc (transition % cue)
                                                                  :id (:id row) :offset elapsed))
                      due? (and remaining (zero? remaining))
                      result (reconcile! app socket output (or force-stop? due?) force-stop?)
                      trigger (when (and (= result :recording) (not ending)
                                         (= (:id row) (:id previous)))
                                (end-trigger previous cue elapsed (:post-match-buffer-seconds config 25)))]
                  (cond
                    (= :finished result)
                    (do (swap! history assoc :armed? false)
                        (publish! app "idle" (if low-space?
                                               "Recording stopped because disk space is low."
                                               "Recording stopped.")))

                    (and (= :recording result) (or ending trigger))
                    (let [scheduled (or ending trigger)
                          left (remaining-buffer scheduled elapsed)]
                      (when trigger (store/schedule-end! db (:id row) trigger))
                      (publish! app "recording"
                                (str (if (= "titan" (:kind scheduled)) "Titan destroyed." "Match ended.")
                                     " Recording stops in " (quot (+ left 999) 1000) "s.")))

                    (and (= :recording result) (:error observation))
                    (publish! app "recording" (str "Recording. HUD detection failed. " (:error observation)))

                    result nil

                    (:outputActive output)
                    (publish! app "blocked" "OBS is already recording. Argus will leave that recording alone.")

                    (and usable-frame?
                         (or (= action :start) (and @game? armed? (= cue :live) (>= count 2))))
                    (start! app socket)

                    (and @game? (not usable-frame?))
                    (publish! app "setup" "No game image from OBS. Check the scene and grant window capture permission.")

                    (:error observation)
                    (publish! app "error" (str "HUD detection failed. " (:error observation)))

                    :else
                    (publish! app "idle" (if (:live-decisions config) "Watching for a Conquest match." "Ready. Press Start recording to capture a match."))))

                :else
                (do (obs/close! @connection)
                    (reset! connection nil)
                    (reset! history {:armed? true})
                    (publish! app "idle" "Waiting for SMITE 2."))))
            (catch InterruptedException e (throw e))
            (catch Exception e
              (obs/close! @connection)
              (reset! connection nil)
              (swap! history assoc :previous nil :count 0)
              (if-let [row (when (and (not @game?) (not (obs-running?)))
                             (first (store/capture-rows db)))]
                (finalize! app row true)
                (publish! app "error" (or (ex-message e) "Capture failed.")))))
          (Thread/sleep (max 20 (- 500 (- (System/currentTimeMillis) tick-start)))))))))
