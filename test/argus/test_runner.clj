(ns argus.test-runner
  (:require [argus.capture :as capture]
            [argus.cache :as cache]
            [argus.decision :as decision]
            [org.httpkit.client :as http]
            [argus.verifier-test]
            [argus.draft-test]
            [argus.shared-test]
            [argus.media :as media]
            [argus.obs :as obs]
            [argus.store :as store]
            [argus.web :as web]
            [clojure.data.json :as json]
            [clojure.test :refer [deftest is run-tests testing]])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.nio.file Files]))

(deftest classification-and-deduplication
  (let [markers (:markers
                 (reduce (fn [state [offset scores]] (decision/observe state offset scores 0.8))
                         {:active {} :markers []}
                         [[0 {:elimination 0.96 :tower 0.3}]
                          [500 {:kill 0.9 :first_blood 0.99}]
                          [1000 {:kill 0.93}]
                          [1500 {:death 0.99 :fire_giant 0.88}]
                          [3000 {:death 0.9}]]))]
    (is (= ["kill" "fire-giant" "death" "death"] (mapv :type markers)))
    (is (:first_blood (first markers)))
    (is (= 0.9 (:confidence (first markers))))
    (is (= 500 (:score_offset_ms (first markers))))
    (is (= 0.99 (get-in markers [0 :scores :first_blood])))
    (is (= [0 1500 1500 3000] (mapv :offset_ms markers)))))

(deftest simultaneous-predictions
  (let [scores {:tower 0.973 :gold_fury 0.849 :phoenix 0.01}
        markers (:markers (decision/observe {:active {} :markers []} 1389000 scores 0.8))]
    (is (= {"tower" 0.973 "gold-fury" 0.849} (into {} (map (juxt :type :confidence) markers))))
    (is (every? #(= scores (:scores %)) markers))
    (is (every? #(= 0.8 (:threshold %)) markers))))

(deftest paused-timeline
  (let [step #(decision/observe %1 %2 %3 0.8)
        start (step media/initial-results 0 {:gold_fury 0.98 :paused 0.01})
        all-hits (zipmap (keys decision/events) (repeat 0.99))
        paused (-> start
                   (step 500 all-hits)
                   (step 1000 (assoc all-hits :paused 0.01))
                   (step 1500 all-hits)
                   (step 250000 (assoc all-hits :paused 0.3)))
        resumed (-> paused
                    (step 250500 {:paused 0.01 :kill 0.93})
                    (step 251000 {:paused 0.02 :tower 0.97})
                    (step 252000 {:gold_fury 0.97 :paused 0.01})
                    (step 260000 all-hits)
                    (step 270000 {:paused 0.01 :assist 0.9})
                    (step 270500 {:paused 0.01}))]
    (is (= (:markers start) (:markers paused)))
    (is (= 260000 (:paused-ms resumed)))
    (is (= [0 250500 251000 252000 270000] (mapv :offset_ms (:markers resumed))))
    (is (= [0 500 1000 2000 10000] (mapv :play_ms (:markers resumed))))
    (is (= ["gold-fury" "kill" "tower" "assist"]
           (mapv :type (decision/timeline (:markers resumed) nil))))
    (is (empty? (:markers (decision/observe media/initial-results 0 all-hits 0.99))))
    (is (empty? (:markers (decision/observe media/initial-results 0 {:paused 0.1} 0.05))))))

(deftest neutral-objective-respawns
  (let [event (fn [type ms] {:type type :offset_ms ms})
        markers [(event "gold-fury" 0) (event "tower" 1000)
                 (event "pyromancer" 2000) (event "fire-giant" 3000)
                 (event "gold-fury" 45000) (event "tower" 46000)
                 (event "pyromancer" 181999) (event "pyromancer" 182000)
                 (event "gold-fury" 239999) (event "gold-fury" 240000)
                 (event "fire-giant" 302999) (event "fire-giant" 303000)]
        timeline (decision/timeline markers nil)]
    (is (= [0 1000 2000 3000 46000 182000 240000 303000] (mapv :offset_ms timeline)))
    (is (= [45000 239999] (mapv :offset_ms (:suppressed (first timeline)))))
    (is (= 3 (count (filter #(= "gold-fury" (:type %))
                            (decision/timeline markers {:gold-fury 45})))))
    (is (= (count markers) (+ (count timeline) (count (mapcat :suppressed timeline)))))))

(deftest tower-review
  (let [tower {:type "tower" :confidence 0.93}
        named (assoc tower :team "order" :tier 1 :lane "left")
        markers (concat [(assoc tower :offset_ms 0 :confidence 0.89)
                         (assoc named :offset_ms 100)
                         (assoc named :offset_ms 200 :confidence 0.99)
                         {:type "phoenix" :offset_ms 300 :confidence 0.81}]
                        (for [i (range 12)] (assoc tower :offset_ms (+ 400 i)))
                        [(assoc tower :offset_ms 500 :confidence 0.98)])
        {:keys [markers tower_review]} (decision/review-timeline markers {})]
    (is (= {"tower" 12 "phoenix" 1} (frequencies (map :type markers))))
    (is (= 500 (:offset_ms (last markers))))
    (is (= [:low-score :duplicate :limit :limit] (mapv :reason tower_review)))
    (is (= 1 (count (:markers (decision/review-timeline [tower] {:tower-threshold 0.93})))))))

(deftest decisions-api
  (let [image (java.awt.image.BufferedImage. 20 20 java.awt.image.BufferedImage/TYPE_INT_RGB)
        response (atom {:status 200 :body (json/write-str {:answers {:kill {:type "noul" :noul 0.92}}})})]
    (with-redefs [decision/api-key (constantly "fake")
                  http/post (fn [url opts]
                              (is (= "https://openrouter.ai/api/v1/decisions" url))
                              (let [request (json/read-str (:body opts) :key-fn keyword)]
                                (is (= "liquid/d1.2" (:model request)))
                                (is (= "noul" (get-in request [:questions :kill :type])))
                                (is (.startsWith (get-in request [:state 1 :image_url :url]) "data:image/jpeg;base64,")))
                              response)]
      (is (= {:kill 0.92} (:scores (decision/decide! image {:kill "Kill?"}))))
      (is (thrown? Exception (decision/decide! image decision/events)))
      (reset! response {:status 401})
      (is (thrown-with-msg? Exception #"401" (decision/decide! image decision/events))))))

(deftest titan-timeline
  (let [step #(decision/observe %1 %2 %3 0.8)
        hit {:titan 0.96}
        single (step media/initial-results 0 hit)
        paused (step single 500 (assoc hit :paused 0.99))
        confirmed (-> paused
                      (step 1000 {:paused 0.01})
                      (step 1500 hit)
                      (step 2000 hit)
                      (step 5000 hit)
                      (step 5500 hit))
        markers (:markers confirmed)]
    (is (empty? (:markers single)))
    (is (empty? (:markers paused)))
    (is (empty? (:markers (step single 500 {:titan 0.85}))))
    (is (= [["titan" 1500]] (mapv (juxt :type :offset_ms) markers)))
    (is (= markers (media/recording-markers markers 10000 {:kind "titan" :offset_ms 1200})))
    (is (= [] (media/recording-markers [] 10000 {:kind "results" :offset_ms 1200})))
    (is (= [1200] (mapv :offset_ms (media/recording-markers [] 10000 {:kind "titan" :offset_ms 1200}))))))

(deftest titan-stop-buffer
  (let [prior {:previous :titan :offset 15000 :count 1}
        trigger (capture/end-trigger prior :titan 15500 25)]
    (is (nil? (capture/end-trigger {} :titan 15000 25)))
    (is (nil? (capture/end-trigger prior :paused 15500 25)))
    (is (= {:kind "titan" :offset_ms 15000 :stop_ms 40000} trigger))
    (is (= trigger (capture/end-trigger prior :end 15500 25)))
    (is (= 1 (capture/remaining-buffer trigger 39999)))
    (is (zero? (capture/remaining-buffer trigger 40000)))
    (is (zero? (capture/remaining-buffer trigger 50000)))
    (is (= {:kind "results" :offset_ms 18000 :stop_ms 48000}
           (capture/end-trigger {:previous :end :count 2} :end 18000 30))))
  (with-redefs [decision/decide! (constantly {:scores {:paused 0.9 :titan 0.99}})]
    (is (= :paused (decision/screen! nil)))))

(deftest buffered-obs-recording
  (let [dir (.toFile (Files/createTempDirectory "obs-buffer" (make-array java.nio.file.attribute.FileAttribute 0)))
        db (str (java.io.File. dir "matches.sqlite"))
        app {:config {:password "test" :live-decisions true :post-match-buffer-seconds 25}
             :command (atom nil) :status (atom {}) :db db}
        times (atom [1000 1500 25000 26000])
        calls (atom [])
        stopped (promise)]
    (try
      (store/initialize! db)
      (let [id (store/create! db "recording" nil (str dir))]
        (spit (java.io.File. dir "recording.mkv") "test")
        (with-redefs [capture/game-running? (constantly true)
                      capture/owned-output? (constantly true)
                      capture/enough-space? (constantly true)
                      capture/screenshot! (fn [& _] (swap! calls conj :frame) :image)
                      media/blank-frame? (constantly false)
                      decision/screen! (constantly :titan)
                      obs/connect! (constantly :socket)
                      obs/request! (fn [_ request]
                                     (case request
                                       "GetRecordStatus" (let [ms (first @times)]
                                                           (swap! times next)
                                                           (swap! calls conj ms)
                                                           {:outputActive true :outputDuration ms})
                                       "StopRecord" (swap! calls conj :stop)))
                      capture/publish! (fn [_ state _] (when (= "idle" state) (deliver stopped true)))]
          (let [worker (capture/watcher! app)]
            (try
              (is (deref stopped 6000 false))
              (is (= [1000 :frame 1500 :frame 25000 26000 :stop] @calls))
              (let [row (store/match-by-id db id)]
                (is (= "queued" (:state row)))
                (is (= 0 (:partial row)))
                (is (= {:kind "titan" :offset_ms 1000 :stop_ms 26000} (store/capture-end row))))
              (finally (future-cancel worker))))))
      (finally (doseq [file (reverse (file-seq dir))] (.delete file))))))

(deftest match-transitions
  (do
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

(deftest browser-file-import
  (let [directory (.toFile (Files/createTempDirectory "argus-import-" (make-array java.nio.file.attribute.FileAttribute 0)))
        db (str (java.io.File. directory "matches.sqlite"))
        library (doto (java.io.File. directory "library") .mkdir)
        original (java.io.File. directory "original.mp4")
        contents (apply str (repeat 100000 "v"))
        app {:db db :library library :status (atom {})}]
    (try
      (spit original contents)
      (store/initialize! db)
      (let [{:keys [server executor port]} (web/start-server! app 0)
            client (HttpClient/newHttpClient)
            send! (fn [endpoint token body]
                    (let [request (doto (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port endpoint)))
                                    (.header "X-Argus-Token" token)
                                    (.header "X-Argus-File-Name" "Guan%20Yu%20%26%20friends.MP4")
                                    (.POST body))]
                      (.send client (.build request) (HttpResponse$BodyHandlers/ofString))))
            state (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port "/api/state")))
            token (get (json/read-str (.body (.send client (.build state) (HttpResponse$BodyHandlers/ofString)))) "token")
            upload #(send! "/api/import-file" %1 (HttpRequest$BodyPublishers/ofString %2))]
        (try
          (is (= 403 (.statusCode (upload "invalid" "video"))))
          (is (= 400 (.statusCode (upload token ""))))
          (with-redefs [media/import-error (constantly "Unsupported format.")]
            (is (= 400 (.statusCode (upload token contents)))))
          (is (empty? (.list library)))
          (is (empty? (store/matches db)))
          (with-redefs [media/import-error (fn [_ path]
                                             (is (= contents (slurp path)))
                                             nil)]
            (let [result (upload token contents)
                  row (store/match-by-id db (get (json/read-str (.body result)) "id"))]
              (is (= 202 (.statusCode result)))
              (is (= "queued" (:state row)))
              (is (= "Guan Yu & friends" (:title row)))
              (is (= (.getCanonicalPath library) (.getParent (java.io.File. (:source row)))))
              (is (= contents (slurp (:source row)))))
            (let [result (send! "/api/import" token (HttpRequest$BodyPublishers/ofString
                                                      (json/write-str {:path (str original)})))]
              (is (= 202 (.statusCode result)))
              (is (= (.getCanonicalPath original)
                     (:source (store/match-by-id db (get (json/read-str (.body result)) "id"))))))
            (is (= 1 (count (.list library)))))
          (finally (.stop server 0) (.shutdownNow executor))))
      (finally (doseq [entry (reverse (file-seq directory))] (.delete entry))))))

(deftest reanalysis-requires-development-mode
  (let [directory (.toFile (Files/createTempDirectory "argus-retry-" (make-array java.nio.file.attribute.FileAttribute 0)))
        db (str (java.io.File. directory "matches.sqlite"))
        client (HttpClient/newHttpClient)]
    (try
      (store/initialize! db)
      (let [id (store/create! db "ready" "sample.mp4" nil)]
        (doseq [development? [false true]]
          (let [app {:db db :status (atom {}) :config {:development-mode? development?}}
                {:keys [server executor port]} (web/start-server! app 0)
                url #(URI/create (str "http://127.0.0.1:" port "/api/" %))
                send! #(.send client (.build %) (HttpResponse$BodyHandlers/ofString))]
            (try
              (let [state (-> (HttpRequest/newBuilder (url "state")) send! .body
                              (json/read-str :key-fn keyword))
                    response (send! (doto (HttpRequest/newBuilder (url "retry"))
                                      (.header "X-Argus-Token" (:token state))
                                      (.POST (HttpRequest$BodyPublishers/ofString
                                              (json/write-str {:id id})))))]
                (is (= development? (get-in state [:matches 0 :retryable])))
                (is (= (if development? 202 403) (.statusCode response)))
                (is (= (if development? "queued" "ready") (:state (store/match-by-id db id)))))
              (finally (.stop server 0) (.shutdownNow executor))))))
      (finally (doseq [entry (reverse (file-seq directory))] (.delete entry))))))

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
            (let [fetch (fn [path]
                          (let [uri (URI/create (str "http://127.0.0.1:" port path))]
                            (.send client (.build (HttpRequest/newBuilder uri))
                                   (HttpResponse$BodyHandlers/ofString))))
                  page (fetch "/")
                  scripts (re-seq #"<script src=\"([^\"]+)\"" (.body page))
                  bundle (fetch "/academy.js")]
              (is (= 200 (.statusCode page)))
              (is (= ["/academy.js"] (mapv second scripts)))
              (is (= 200 (.statusCode bundle)))
              (is (= "text/javascript; charset=utf-8"
                     (.orElse (.firstValue (.headers bundle) "Content-Type") nil)))
              (is (.contains (.body bundle) "Select an event to review it")))
            (store/state! db id "processing" nil)
            (store/save-preview! db id "live" [{:type "kill" :offset_ms 1500}])
            (let [response (.send client (.build (.header request "Range" "bytes=2-5"))
                                  (HttpResponse$BodyHandlers/ofString))]
              (is (= 206 (.statusCode response)))
              (is (= "cdef" (.body response))))
            (let [url #(URI/create (str "http://127.0.0.1:" port "/api/" %))
                  send-request #(.send client (.build %) (HttpResponse$BodyHandlers/ofString))
                  state (send-request (HttpRequest/newBuilder (url "state")))
                  token (get (json/read-str (.body state)) "token")
                  remove-status (fn [key match-id]
                                  (.statusCode
                                   (send-request
                                    (doto (HttpRequest/newBuilder (url "remove"))
                                      (.header "X-Argus-Token" key)
                                      (.POST (HttpRequest$BodyPublishers/ofString
                                              (json/write-str {:id match-id})))))))
                  other (store/create! db "queued" (str file) nil)]
              (let [live (first (:matches (json/read-str (.body state) :key-fn keyword)))]
                (is (= "processing" (:state live)))
                (is (and (:incomplete live) (:playable live)))
                (is (= [1500] (mapv :offset_ms (:markers live))))
                (is (= "fixture" (get-in live [:previous :detector])))
                (is (= "imported" (:origin live)))
                (is (= "sample" (:title live)))
                (is (= 1500 (get-in live [:thumbnail :offset_ms])))
                (let [path (get-in live [:thumbnail :url])
                      thumb (fn [path]
                              (send-request (HttpRequest/newBuilder
                                             (URI/create (str "http://127.0.0.1:" port path)))))
                      calls (atom [])]
                  (with-redefs [media/thumbnail! (fn [_ path ms]
                                                  (swap! calls conj [path ms])
                                                  (.getBytes "preview"))]
                    (is (= 200 (.statusCode (thumb path))))
                    (is (= "preview" (.body (thumb path))))
                    (is (= 404 (.statusCode (thumb (str "/thumbnail/" id "/9000")))))
                    (is (= [[(str file) 1500]] @calls))))
                (is (not (contains? live :preview))))
              (store/state! db id "error" "interrupted")
              (is (= 403 (remove-status "invalid" id)))
              (doseq [state ["queued" "processing" "starting" "recording" "stopping"]]
                (store/state! db other state nil)
                (is (= 409 (remove-status token other))))
              (is (= 200 (remove-status token id)))
              (is (= 409 (remove-status token id)))
              (is (= [other] (mapv :id (store/matches db))))
              (store/finish! db other (str file) 8000 "fixture" [])
              (is (= 200 (remove-status token other)))
              (is (empty? (store/matches db)))
              (is (= "abcdefghij" (slurp file))))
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

(deftest import-compatibility
  (let [video {:codec_type "video" :codec_name "h264" :codec_tag_string "avc1" :pix_fmt "yuv420p"}
        audio {:codec_type "audio" :codec_name "aac" :profile "LC"}
        info {:format {:format_name "mov,mp4,m4a,3gp,3g2,mj2" :duration "2.50"}
              :streams [video audio]}]
    (is (media/direct-playback? "test.MP4" info))
    (is (media/direct-playback? "test.mp4" (assoc info :streams [video])))
    (is (not (media/direct-playback? "test.mkv" info)))
    (doseq [bad [(assoc-in info [:format :format_name] "matroska,webm")
                 (assoc-in info [:streams 0 :codec_name] "hevc")
                 (assoc-in info [:streams 0 :pix_fmt] "yuv420p10le")
                 (assoc-in info [:streams 1 :codec_name] "opus")
                 (assoc info :streams [audio])]]
      (is (not (media/direct-playback? "test.mp4" bad))))))

(deftest concurrent-frame-decisions
  (let [next-frame (atom -1)
        second-done (promise)
        reports (atom [])
        read! (fn [image]
                (let [i (swap! next-frame inc)]
                  (when (< i 5)
                    (.setRGB image 0 0 i)
                    (* 500 i))))]
    (with-redefs [decision/decide!
                  (fn [image _]
                    (let [i (bit-and 255 (.getRGB image 0 0))]
                      (case i
                        0 (when-not (deref second-done 3000 false)
                            (throw (ex-info "Requests did not overlap." {})))
                        1 (deliver second-done true)
                        nil)
                      {:scores {:kill (if (zero? (bit-and 255 (.getRGB image 0 0))) 0.95 0.1)}
                       :usage {:input_tokens (inc i) :cost 0.01}}))]
      (let [result (media/scan-frames! read! 2 5 0.8 #(swap! reports conj [%1 (:requests %2)]))]
        (is (= [[0 1] [500 2] [1000 3] [1500 4] [2000 5]] @reports))
        (is (= [0] (mapv :offset_ms (:markers result))))
        (is (= {:requests 5 :input_tokens 15 :cost 0.05} (:usage result)))))))

(deftest concurrent-frame-limits
  (let [calls (atom 0)]
    (with-redefs [decision/decide! (fn [& _] (swap! calls inc) {:scores {}})]
      (is (thrown-with-msg? Exception #"limit reached"
                            (media/scan-frames! (constantly 0) 2 2 0.8 (constantly nil))))
      (is (<= 1 @calls 2)))
    (with-redefs [decision/decide! (fn [& _] (throw (ex-info "HTTP 429" {})))]
      (is (thrown-with-msg? Exception #"HTTP 429"
                            (media/scan-frames! (constantly 0) 2 5 0.8 (constantly nil)))))))

(defn response-json [probability]
  (json/write-str {:answers (into {} (for [k (keys decision/events)]
                                       [k {:type "noul" :noul (if (= :fire_giant k) probability 0.01)}]))
                   :usage {:input_tokens 10 :cost 0.001}}))

(deftest persistent-decisions
  (let [dir (.toFile (Files/createTempDirectory "cache-test" (make-array java.nio.file.attribute.FileAttribute 0)))
        db (str (java.io.File. dir "matches.sqlite"))
        video (java.io.File. dir "source.mp4")
        calls (atom 0)
        run (fn [scan]
              (let [frame (atom -1)]
                (media/scan-frames! (fn [_] (get [0 500 1000] (swap! frame inc)))
                                    1 2 0.8 (constantly nil) scan)))]
    (try
      (store/initialize! db)
      (spit video "original")
      (with-redefs [decision/submit-raw! (fn [& _]
                                           (case (swap! calls inc)
                                             1 (response-json 0.75)
                                             2 "{}"
                                             (response-json 0.05)))]
        (is (thrown-with-msg? Exception #"invalid OpenRouter" (run (cache/load-scan db video 2))))
        (store/initialize! db)
        (let [partial (cache/load-scan db video 2)
              result (run partial)]
          (is (= [0] (keys (:frames partial))))
          (is (= 4 @calls))
          (is (= {:requests 2 :cached 1 :input_tokens 20 :cost 0.002} (:usage result)))
          (is (empty? (:markers result)))
          (cache/complete! partial (:offsets result))))
      (with-redefs [decision/api-key (fn [] (throw (AssertionError. "Unexpected key lookup")))
                    media/scan-video! (fn [& _] (throw (AssertionError. "Unexpected decode")))]
        (let [result (media/cached-analysis! db {:decision-threshold 0.7 :decision-max-requests 1}
                                             video 1500 (constantly nil))]
          (is (= {:requests 0 :cached 3} (:usage result)))
          (is (= [0] (mapv :offset_ms (:markers result))))))
      (let [higher (cache/load-scan db video 4)]
        (is (= 3 (count (:frames higher))))
        (is (nil? (:complete higher))))
      (with-redefs [decision/instructions "changed prompt"]
        (is (empty? (:frames (cache/load-scan db video 2)))))
      (with-redefs [decision/model "different-model"]
        (is (empty? (:frames (cache/load-scan db video 2)))))
      (spit video "replaced")
      (is (empty? (:frames (cache/load-scan db video 2))))
      (finally (doseq [file (reverse (file-seq dir))] (.delete file))))))

(deftest live-timeline-and-interruption
  (let [dir (.toFile (Files/createTempDirectory "live-timeline" (make-array java.nio.file.attribute.FileAttribute 0)))
        db (str (java.io.File. dir "matches.sqlite"))
        video (java.io.File. dir "test.mp4")
        progress (atom nil)
        app {:db db :config {} :progress progress :library dir}
        current #(first (web/library-state db progress))
        info {:format {:duration "30" :format_name "mp4"}
              :streams [{:codec_type "video" :codec_name "h264" :codec_tag_string "avc1" :pix_fmt "yuv420p"}]}]
    (try
      (spit video "preview playback")
      (store/initialize! db)
      (let [id (store/create! db "queued" (str video) nil)
            old [{:type "assist" :offset_ms 5000 :confidence 0.91}]]
        (store/finish! db id (str video) 30000 "previous" old)
        (store/retry! db id)
        (with-redefs [media/metadata (constantly info)
                      media/cached-analysis!
                      (fn [_ _ _ _ report]
                        (is (:incomplete (current)))
                        (is (empty? (:markers (current))))
                        (is (= old (get-in (current) [:previous :markers])))
                        (let [i (atom -1)
                              answers [{:gold_fury 0.99 :tower 0.82}
                                       {:paused 0.99 :kill 0.99}
                                       {:paused 0.01 :death 0.98}
                                       {:paused 0.01 :gold_fury 0.95}]]
                          (with-redefs [decision/decide!
                                        (fn [& _]
                                          (when (= 1 @i)
                                            (let [row (current)]
                                              (is (= "processing" (:state row)))
                                              (is (:playable row))
                                              (is (= ["gold-fury"] (mapv :type (:markers row))))
                                              (is (= 1 (count (:tower_review row))))))
                                          {:scores (answers @i)})]
                            (media/scan-frames!
                             (fn [_] (get [1000 1500 3000 5000] (swap! i inc))) 1 5 0.8 report)))
                        (throw (ex-info "Simulated interruption" {})))]
          (media/analyze! app (store/match-by-id db id)))
        (is (= "error" (:state (current))))
        (is (= ["gold-fury" "death"] (mapv :type (:markers (current)))))
        (is (= 1 (count (get-in (current) [:markers 0 :suppressed]))))
        (is (= old (get-in (current) [:previous :markers])))
        (store/state! db id "processing" nil)
        (store/initialize! db)
        (is (= "error" (:state (current))))
        (is (:incomplete (current)))
        (is (= [1000 3000] (mapv :offset_ms (:markers (current)))))
        (is (store/retry! db id))
        (store/finish! db id (str video) 30000 "final" [])
        (is (not (:incomplete (current))))
        (is (nil? (:previous (current))))
        (is (empty? (:markers (current)))))
      (finally (doseq [entry (reverse (file-seq dir))] (.delete entry))))))

(deftest processing-estimates
  (let [sample {:stage :analysis :start 0 :updated 10000 :position_ms 20000 :duration_ms 80000}]
    (is (nil? (:remaining_ms (media/progress-at sample 9000))))
    (is (= 30000 (:remaining_ms (media/progress-at sample 10000))))
    (is (:stale (media/progress-at sample 26000)))
    (is (nil? (:remaining_ms (media/progress-at sample 26000))))
    (is (nil? (:remaining_ms (media/progress-at (assoc sample :position_ms 0) 10000))))))

(deftest ^:media synthetic-video-analysis
  (when (= "1" (System/getenv "ARGUS_TEST_MEDIA"))
    (let [directory (.toFile (Files/createTempDirectory "argus-media-" (make-array java.nio.file.attribute.FileAttribute 0)))
          asset (fn [name] (str (java.io.File. directory name)))
          config {:ffmpeg "ffmpeg" :ffprobe "ffprobe"}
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
        (let [source (asset "direct.mp4")
              id (store/create! db "queued" source nil)]
          (media/run-command! ["ffmpeg" "-loglevel" "error" "-i" (asset "sample.mkv")
                               "-c" "copy" source] 15)
          (is (nil? (media/import-error config source)))
          (clojure.java.io/copy (java.io.File. (asset "sample.mkv")) (java.io.File. (asset "fake.mp4")))
          (is (some? (media/import-error config (asset "fake.mp4"))))
          (with-redefs [decision/api-key (constantly "test")
                        media/make-playback! (fn [& _] (throw (AssertionError. "Unexpected conversion")))
                        media/scan-video! (fn [_ video _]
                                            (is (= source (str video)))
                                            {:markers [] :usage {:requests 1}})]
            (media/analyze! {:db db :config config :library directory} (store/match-by-id db id)))
          (is (= source (:playback (store/match-by-id db id))))
          (is (= "ready" (:state (store/match-by-id db id))))
          (is (store/remove-match! db id))
          (is (.isFile (java.io.File. source))))
        (let [id (store/create! db "queued" (asset "sample.mkv") "obs")
              progress (atom nil)
              samples (atom [])]
          (is (= 1 (:queue_position (first (web/library-state db progress)))))
          (add-watch progress :test (fn [_ _ _ sample] (when sample (swap! samples conj sample))))
          (with-redefs [decision/api-key (constantly "test")
                        decision/submit-raw! (fn [image _]
                                               (is (= 960 (.getWidth image)))
                                               (response-json (if (some #(< % 100) (media/signature image))
                                                                0.95 0.1)))]
            (media/analyze! {:db db :progress progress :library directory :config config}
                            (store/match-by-id db id)))
          (is (re-find #"liquid/d1.2.*requests" (or (:detector (store/match-by-id db id)) "")))
          (with-redefs [decision/api-key (constantly "test")
                        decision/instructions "different prompt"
                        decision/submit-raw! (fn [& _] (throw (AssertionError. "Unexpected paid request")))]
            (let [other (store/create! db "queued" (asset "sample.mkv") nil)]
              (media/analyze! {:db db :library directory :config (assoc config :decision-max-requests 1)}
                              (store/match-by-id db other))
              (is (re-find #"decision-max-requests" (:error (store/match-by-id db other))))))
          (is (nil? @progress))
          (is (= #{:conversion :analysis} (set (map :stage (filter #(pos? (:position_ms %)) @samples)))))
          (let [{:keys [state error markers playback]} (first (filter #(= id (:id %)) (store/matches db)))]
            (is (= "ready" state) error)
            (is (= ["fire-giant"] (mapv :type markers)))
            (is (and (seq markers) (<= 1000 (:offset_ms (first markers)) 1250)))
            (is (and playback (.isFile (java.io.File. playback))))))
        (finally
          (doseq [entry (reverse (file-seq directory))] (.delete entry)))))))

(deftest timestamped-match-notes
  (let [file (java.io.File/createTempFile "argus-notes" ".sqlite")
        db (.getPath file)]
    (try
      (store/initialize! db)
      (let [id (store/create! db "ready" "match.mp4" nil)
            note {:id id :role "player" :body "Rotate" :offset_ms 500}
            notes #(-> (web/library-state db nil) first :notes)]
        (store/save-playback! db id "match.mp4" 1000)
        (is (store/set-clock! db id -12000))
        (is (store/save-note! db note))
        (is (store/save-note! db (assoc note :role "coach" :offset_ms 0)))
        (is (not (store/save-note! db (assoc note :offset_ms 1001))))
        (store/finish! db id "match.mp4" 1000 "new" [])
        (is (= -12000 (:clock_offset_ms (first (web/library-state db nil)))))
        (is (store/set-clock! db id nil))
        (is (nil? (:clock_offset_ms (store/match-by-id db id))))
        (is (= ["coach" "player"] (mapv :role (notes))))
        (let [key (:note_id (last (notes)))]
          (is (store/save-note! db (assoc note :note_id key :body "Ward")))
          (is (= "Ward" (:body (last (notes)))))
          (is (not (store/delete-note! db "other" key)))
          (is (store/delete-note! db id key)))
        (is (store/remove-match! db id))
        (with-open [conn (store/connection db)]
          (is (empty? (store/query conn "SELECT * FROM review_notes")))))
      (finally (.delete file)))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'argus.test-runner 'argus.verifier-test 'argus.draft-test 'argus.shared-test)]
    (shutdown-agents)
    (System/exit (if (zero? (+ fail error)) 0 1))))
