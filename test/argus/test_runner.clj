(ns argus.test-runner
  (:require [argus.capture :as capture]
            [argus.media :as media]
            [argus.obs :as obs]
            [argus.store :as store]
            [argus.web :as web]
            [clojure.test :refer [deftest is run-tests testing]])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpResponse$BodyHandlers]
           [java.nio.file Files]))

(deftest classification-and-deduplication
  (let [hud (media/profile nil)
        frames ["You have slain Anhur!" "ASSIST!" "You were slain by Anhur!"
                "Enemy Tier 1 left lane tower destroyed" "Allied Phoenix destroyed"
                "Oni Fury secured" "Fire Giant killed" "Pyromancer slain"]
        text (clojure.string/join "\n" frames)
        cues (media/event-cues hud text)
        initial {:active {} :markers []}
        [first-frame second-frame third-frame after-gap repeated]
        (rest (reductions #(media/observe-events %1 %2 cues) initial [250 500 750 2000 2250]))]
    (is (= #{"kill" "death" "assist" "tower" "phoenix" "gold-fury" "fire-giant" "pyromancer"}
           (set (map :type (vals cues)))))
    (is (empty? (media/event-cues hud "Anhur killed Athena\nGold Fury respawns soon")))
    (is (empty? (:markers first-frame)))
    (is (= 8 (count (:markers second-frame)) (count (:markers third-frame)) (count (:markers after-gap))))
    (is (= 16 (count (:markers repeated))))
    (is (= #{250 2000} (set (map :offset_ms (:markers repeated)))))
    (is (some #(= {:type "tower" :lane "left" :tier "1" :team "enemy"}
                  (select-keys % [:type :lane :tier :team])) (vals cues)))))

(deftest match-transitions
  (let [hud (media/profile nil)]
    (is (nil? (media/screen-state hud "1:23")))
    (is (= :live (media/screen-state hud "1:23\n1 / 2 / 3")))
    (is (= :end (media/screen-state hud "Victory")))
    (is (= :lobby (media/screen-state hud "Return to lobby")))
    (is (= [1 2 1 1 2 3]
           (mapv :count (rest (reductions capture/transition {} [:live :live nil :end :end :end])))))
    (is (false? (:armed? (capture/transition {:armed? false} :live))))
    (is (true? (:armed? (capture/transition {:armed? false} :lobby))))))

(deftest range-parsing
  (is (= [0 9] (web/byte-range nil 10)))
  (is (= [0 0] (web/byte-range "bytes=0-0" 10)))
  (is (= [7 9] (web/byte-range "bytes=-3" 10)))
  (is (= [7 9] (web/byte-range "bytes=7-" 10)))
  (is (= [7 9] (web/byte-range "bytes=7-99" 10)))
  (doseq [range ["bytes=10-" "bytes=5-4" "bytes=0-1,2-3" "bytes=-" "bytes=-0"
                 "bytes=3-1000000000000000000000"]]
    (is (nil? (web/byte-range range 10)))))

(deftest recovery-and-playback
  (let [directory (.toFile (Files/createTempDirectory "argus-tests-" (make-array java.nio.file.attribute.FileAttribute 0)))
        db (str (java.io.File. directory "matches.sqlite"))
        file (java.io.File. directory "sample.mp4")
        app {:db db :status (atom {}) :command (atom nil)}]
    (try
      (spit file "abcdefghij")
      (store/initialize! db)
      (let [id (store/create! db "queued" (str file) nil)
            marker {:type "tower" :offset_ms 4321 :confidence 0.8}]
        (store/finish! db id (str file) 8000 "fixture" [marker])
        (is (= [marker] (:markers (first (store/matches db)))))
        (is (store/retry! db id))
        (is (not (store/retry! db id)))
        (store/state! db id "processing" nil)
        (store/initialize! db)
        (is (= "error" (:state (store/match-by-id db id))))
        (is (= [marker] (:markers (first (store/matches db)))))
        (let [{:keys [server executor port]} (web/start-server! app 0)
              client (HttpClient/newHttpClient)
              request (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port "/video/" id)))]
          (try
            (let [response (.send client (.build (.header request "Range" "bytes=2-5"))
                                  (HttpResponse$BodyHandlers/ofString))]
              (is (= 206 (.statusCode response)))
              (is (= "cdef" (.body response))))
            (finally (.stop server 0) (.shutdownNow executor)))))
      (finally (doseq [entry (reverse (file-seq directory))] (.delete entry))))))

(deftest foreign-obs-recordings-are-not-stopped
  (let [calls (atom [])
        row {:id "recording" :created (str (java.time.Instant/now)) :capture_directory "/dedicated"}
        app {:db nil :status (atom {})}]
    (with-redefs [store/capture-rows (constantly [row])
                  obs/request! (fn [_ request] (swap! calls conj request)
                                 {:recordDirectory "/unrelated"})]
      (is (= :blocked (capture/reconcile! app nil {:outputActive true :outputDuration 0} true false)))
      (is (= ["GetRecordDirectory"] @calls)))))

(deftest ^:media synthetic-video-analysis
  (when (= "1" (System/getenv "ARGUS_TEST_MEDIA"))
    (let [directory (.toFile (Files/createTempDirectory "argus-media-" (make-array java.nio.file.attribute.FileAttribute 0)))
          asset (fn [name] (str (java.io.File. directory name)))
          config {:ffmpeg "ffmpeg" :ffprobe "ffprobe" :tesseract "tesseract"}
          db (asset "matches.sqlite")]
      (try
        (media/run-command!
         ["ffmpeg" "-nostdin" "-loglevel" "error"
          "-f" "lavfi" "-i" "color=c=white:s=1920x1080:r=12:d=1"
          "-f" "lavfi" "-i" "color=c=white:s=1920x1080:r=8:d=1.5"
          "-filter_complex"
          "[1:v]drawtext=text=Fire Giant slain:x=270:y=180:fontsize=76:fontcolor=black[event];[0:v][event]concat=n=2:v=1:a=0[v]"
          "-map" "[v]" "-fps_mode" "vfr" "-threads" "2" "-c:v" "libx264" "-pix_fmt" "yuv420p"
          (asset "sample.mkv")] 60)
        (store/initialize! db)
        (let [id (store/create! db "queued" (asset "sample.mkv") nil)]
          (media/analyze! {:db db :library directory :config config :hud (media/profile nil)}
                          (store/match-by-id db id))
          (let [{:keys [state error markers playback]} (first (store/matches db))]
            (is (= "ready" state) error)
            (is (= ["fire-giant"] (mapv :type markers)))
            (is (and (seq markers) (<= 1000 (:offset_ms (first markers)) 1250)))
            (is (and playback (.isFile (java.io.File. playback))))))
        (finally
          (doseq [entry (reverse (file-seq directory))] (.delete entry)))))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'argus.test-runner)]
    (shutdown-agents)
    (System/exit (if (zero? (+ fail error)) 0 1))))
