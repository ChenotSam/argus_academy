(ns argus.media
  (:require [argus.cache :as cache]
            [argus.decision :as decision]
            [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [argus.store :as store])
  (:import [java.awt.image BufferedImage DataBufferByte]
           [java.nio.file Files]
           [java.util UUID]
           [java.util.concurrent Callable ExecutionException Executors Future TimeUnit]))

(defn process! [args]
  (.start (ProcessBuilder. ^java.util.List (mapv str args))))

(defn run-with-output! [args timeout-seconds consume]
  (let [process (process! args)
        stdout (future (with-open [stream (.getInputStream process)] (consume stream)))
        stderr (future (slurp (.getErrorStream process)))]
    (try
      (.close (.getOutputStream process))
      (when-not (.waitFor process timeout-seconds TimeUnit/SECONDS)
        (throw (ex-info (str (first args) " timed out.") {})))
      (when-not (zero? (.exitValue process))
        (throw (ex-info (str (first args) " failed. " (str/trim @stderr)) {})))
      @stdout
      (finally (.destroyForcibly process)))))

(defn run-command! [args timeout-seconds]
  (run-with-output! args timeout-seconds slurp))

(defn thumbnail! [config path offset-ms]
  (run-with-output! [(or (:ffmpeg config) "ffmpeg") "-nostdin" "-v" "error"
                     "-protocol_whitelist" "file,pipe" "-threads" "1"
                     "-ss" (str offset-ms "ms") "-i" path "-map" "0:v:0"
                     "-an" "-frames:v" "1" "-filter_threads" "1" "-vf" "scale=480:-2"
                     "-threads" "1" "-c:v" "mjpeg" "-q:v" "4" "-f" "image2pipe" "pipe:1"]
                    10 #(.readAllBytes %)))

(defn signature [^BufferedImage image]
  (let [scaled (BufferedImage. 32 16 BufferedImage/TYPE_BYTE_GRAY)
        graphics (.createGraphics scaled)]
    (try
      (.drawImage graphics image 0 0 32 16 nil)
      (.getPixels (.getRaster scaled) 0 0 32 16 (int-array 512))
      (finally (.dispose graphics)))))

(defn blank-frame? [image]
  (let [sample (signature image)]
    (<= (- (reduce max sample) (reduce min sample)) 5)))

(defn metadata [config path]
  (json/read-str
   (run-command! [(:ffprobe config) "-v" "error" "-protocol_whitelist" "file,pipe" "-show_streams" "-show_format" "-of" "json" path] 30)
   :key-fn keyword))

(defn now-ms [] (quot (System/nanoTime) 1000000))

(defn stage! [progress id stage duration]
  (let [start (now-ms)]
    (fn [position & [usage]]
      (when progress
        (let [previous @progress
              offset (max 0 (min position duration))]
          (when (or (not= stage (:stage previous)) (> offset (:position_ms previous)))
            (reset! progress (merge usage {:id id :stage stage :duration_ms duration
                              :position_ms offset :start start :updated (now-ms)}))))))))

(defn progress-at [{:keys [start updated position_ms duration_ms] :as sample} now]
  (let [elapsed (- now start)
        stale? (> (- now updated) 15000)]
    (cond-> (assoc (select-keys sample [:stage :duration_ms :position_ms :requests :cached :cost :input_tokens])
                   :elapsed_ms elapsed :stale stale?)
      (and (not stale?) (>= elapsed 10000) (pos? position_ms) (< position_ms duration_ms))
      (assoc :remaining_ms (Math/round (* (double (- duration_ms position_ms))
                                          (/ (double elapsed) position_ms)))))))

(defn playback-progress! [report stream]
  (with-open [reader (io/reader stream)]
    (doseq [line (line-seq reader)]
      (when-let [[_ us] (re-matches #"out_time_us=(\d+)" line)]
        (report (quot (parse-long us) 1000))))))

(defn make-playback! [config source target report]
  (run-with-output! [(:ffmpeg config) "-progress" "pipe:1" "-nostats" "-nostdin" "-hide_banner" "-loglevel" "error" "-n"
                 "-protocol_whitelist" "file,pipe" "-i" source "-map" "0:v:0" "-map" "0:a:0?" "-c:v" "libx264" "-preset" "veryfast"
                 "-pix_fmt" "yuv420p" "-c:a" "aac" "-fps_mode" "passthrough" "-movflags" "+faststart"
                 "-avoid_negative_ts" "make_zero" target]
        (* 12 60 60) (partial playback-progress! report)))

(defn- apply-answer [results offset {:keys [scores cached] billed :usage} threshold report]
  (let [totals (if cached
                 (update (:usage results) :cached (fnil inc 0))
                 (merge-with + (update (:usage results) :requests inc)
                             (into {} (filter (comp number? val))
                                   (select-keys billed [:cost :input_tokens]))))
        observed (decision/observe results (max 0 offset) scores threshold)]
    ;; Publish in timestamp order, including refinements to earlier markers.
    (report offset (cond-> totals
                     (not (identical? (:markers observed) (:markers results)))
                     (assoc :markers (:markers observed))))
    (assoc observed :usage totals :offsets (conj (:offsets results) offset))))

(def initial-results {:active {} :markers [] :usage {:requests 0} :offsets []})

(defn scan-frames! [read-frame! parallelism limit threshold report & [scan]]
  ;; A buffer belongs to its request until the result is consumed in video order.
  (let [pool (Executors/newFixedThreadPool parallelism)
        buffers (vec (repeatedly parallelism #(BufferedImage. 960 540 BufferedImage/TYPE_3BYTE_BGR)))
        consume (fn [results [offset ^Future task]]
                  (let [answer (try (.get task)
                                    (catch ExecutionException e (throw (.getCause e))))]
                    (apply-answer results offset answer threshold report)))]
    (try
      (loop [pending clojure.lang.PersistentQueue/EMPTY
             index 0
             requests 0
             results initial-results]
        (if (= parallelism (count pending))
          (recur (pop pending) index requests (consume results (peek pending)))
          (let [image (buffers (mod index parallelism))]
            (if-let [offset (read-frame! image)]
              (let [scores (get (:frames scan) offset)]
                (when (and (not scores) (>= requests limit))
                  (throw (ex-info "Decision request limit reached. Analysis incomplete." {})))
                (let [task (.submit pool ^Callable
                                    (bound-fn []
                                      (cond scores {:scores scores :cached true}
                                            scan (cache/classify! scan offset image)
                                            :else (decision/decide! image decision/events))))]
                  (recur (conj pending [offset task]) (inc index)
                         (if scores requests (inc requests)) results)))
              (reduce consume results pending)))))
      (finally
        (.shutdown pool)
        (when-not (.awaitTermination pool 32 TimeUnit/SECONDS)
          (.shutdownNow pool))))))

(defn scan-video! [config video report]
  (let [scan-fps (:scan-fps config 2)
        _ (when-not (#{1 2 4} scan-fps)
            (throw (ex-info "Set :scan-fps to 1, 2, or 4." {:scan-fps scan-fps})))
        threshold (:decision-threshold config 0.8)
        limit (:decision-max-requests config 6000)
        _ (when-not (and (pos-int? limit) (number? threshold) (< 0 threshold) (<= threshold 1))
            (throw (ex-info "Invalid decision threshold or request limit." {})))
        interval (- (/ 1.0 scan-fps) 0.000001)
        parallelism (:decision-concurrency config 4)
        _ (when-not (and (pos-int? parallelism) (<= parallelism 16))
            (throw (ex-info "Set :decision-concurrency to an integer from 1 to 16." {})))
        timestamps (java.util.concurrent.LinkedBlockingQueue.)
        process (process! [(:ffmpeg config) "-nostdin" "-hide_banner" "-loglevel" "info"
                           "-protocol_whitelist" "file,pipe" "-i" video "-an" "-sn"
                           "-vf" (str "select=isnan(prev_selected_t)+gte(t-prev_selected_t\\," interval
                                      "),showinfo,scale=960:540:force_original_aspect_ratio=decrease,pad=960:540:(ow-iw)/2:(oh-ih)/2,format=bgr24")
                           "-fps_mode" "passthrough" "-threads:v" "1" "-f" "rawvideo" "pipe:1"])
        diagnostics (atom nil)
        stderr (future
                 (with-open [reader (io/reader (.getErrorStream process))]
                   (doseq [line (line-seq reader)]
                     (if-let [[_ pts] (re-find #"\bpts_time:([-+\d.eE]+)" line)]
                       (.put timestamps (Math/round (* 1000 (Double/parseDouble pts))))
                       (reset! diagnostics line)))))]
    (try
      (.close (.getOutputStream process))
      (with-open [frames (.getInputStream process)]
        (let [read-frame! (fn [^BufferedImage image]
                            (let [pixels (.getData ^DataBufferByte (-> image .getRaster .getDataBuffer))
                                  size (.readNBytes frames pixels 0 (alength pixels))]
                              (when (pos? size)
                                (let [offset (.poll timestamps 10 TimeUnit/SECONDS)]
                                  (when-not (and (= size (alength pixels)) offset)
                                    (throw (ex-info "FFmpeg returned an incomplete frame or no video timestamp." {})))
                                  offset))))
              results (scan-frames! read-frame! parallelism limit threshold report (:scan-cache config))]
          (when-not (and (.waitFor process 15 TimeUnit/SECONDS)
                         (zero? (.exitValue process)))
            (throw (ex-info (str "Video analysis failed. " @diagnostics) {})))
          @stderr
          results))
      (finally (.destroyForcibly process)))))

(defn duration-ms [metadata]
  (Math/round (* 1000 (Double/parseDouble (get-in metadata [:format :duration])))))

(def import-requirements
  "Choose an MP4 with H.264 video (8-bit 4:2:0) and AAC-LC audio or no audio.")

(defn mp4-path? [path]
  (str/ends-with? (str/lower-case (str path)) ".mp4"))

(defn direct-playback? [path {:keys [format streams]}]
  (let [tracks #(filter (fn [stream] (= % (:codec_type stream))) streams)
        video (first (tracks "video"))]
    (and (mp4-path? path)
         (some #{"mp4"} (str/split (:format_name format "") #","))
         (not= "qt  " (get-in format [:tags :major_brand]))
         (= "h264" (:codec_name video))
         (#{"avc1" "avc3"} (:codec_tag_string video))
         (= "yuv420p" (:pix_fmt video))
         (not= 1 (get-in video [:disposition :attached_pic]))
         (every? #(and (= "aac" (:codec_name %)) (= "LC" (:profile %))) (tracks "audio"))
         (try (pos? (duration-ms {:format format})) (catch Exception _ false)))))

(defn import-error [config path]
  (if-not (mp4-path? path)
    import-requirements
    (try
      (when-not (direct-playback? path (metadata config path)) import-requirements)
      (catch Exception _
        "Could not inspect the MP4. Check that the file is readable and FFprobe is configured."))))

(defn cached-analysis! [db config video duration report]
  (let [fps (:scan-fps config 2)
        threshold (:decision-threshold config 0.8)
        limit (:decision-max-requests config 6000)
        {:keys [complete frames] :as scan} (cache/load-scan db video fps)]
    (when-not (and (#{1 2 4} fps) (pos-int? limit) (number? threshold) (< 0 threshold) (<= threshold 1))
      (throw (ex-info "Invalid scan rate, decision threshold or request limit." {})))
    (if complete
      (reduce (fn [results offset]
                ;; A complete cache replay publishes once in finish!, without
                ;; rewriting the growing timeline for each cached hit.
                (apply-answer results offset {:scores (frames offset) :cached true} threshold
                              (fn [ms usage] (report ms (dissoc usage :markers)))))
              initial-results complete)
      (do
        ;; Shared timestamps vary with the sampling rate. Enforce the exact
        ;; cap in scan-frames! even when this optimistic estimate fits.
        (when (> (* duration fps) (* 1000 (+ limit (count frames))))
          (throw (ex-info "Estimated requests exceed :decision-max-requests. Reduce :scan-fps or raise the limit in config.edn and restart." {})))
        (when (empty? frames) (decision/api-key))
        (let [results (scan-video! (assoc config :scan-cache scan) video report)]
          (when (seq (:offsets results)) (cache/complete! scan (:offsets results)))
          results)))))

(defn recording-markers [markers duration ending]
  (let [valid (filterv #(<= (:offset_ms %) duration) markers)]
    (if (and (= "titan" (:kind ending)) (<= 0 (:offset_ms ending) duration)
             (not-any? #(= "titan" (:type %)) valid))
      (vec (sort-by :offset_ms (conj valid {:type "titan" :offset_ms (:offset_ms ending)
                                            :source "live-capture"})))
      valid)))

(defn analyze! [{:keys [config db library progress]} {:keys [id source playback] :as row}]
  (let [target (io/file library (str id "-" (UUID/randomUUID) ".mp4"))]
    (store/state! db id "processing" nil)
    (try
      (when-not (and source (.isFile (io/file source)))
        (throw (ex-info "Original recording is missing." {})))
      (let [info (metadata config source)
            direct? (direct-playback? source info)
            cached? (and playback (not= source playback) (.isFile (io/file playback)))
            video (cond direct? (io/file source)
                        cached? (io/file playback)
                        :else target)
            original-duration (duration-ms info)
            ;; Only OBS recordings and older library entries may need conversion.
            _ (when (= video target)
                (decision/api-key)
                (let [convert (stage! progress id :conversion original-duration)]
                  (convert 0)
                  (make-playback! config source video convert)))
            duration (if direct? original-duration (duration-ms (metadata config video)))]
        (when (> (abs (- duration original-duration)) 500)
          (throw (ex-info "Playback duration differs from the original by more than 0.5 seconds." {})))
        (when (not= playback (str video))
          (store/save-playback! db id (str video) duration))
        (let [scan (stage! progress id :analysis duration)
              _ (scan 0)
              _ (store/save-preview! db id decision/version [])
              publish! (fn [offset {:keys [markers] :as usage}]
                         (when markers
                           (store/save-preview! db id decision/version
                                                (filterv #(<= (:offset_ms %) duration) markers)))
                         (scan offset (dissoc usage :markers)))
              {:keys [markers usage]} (cached-analysis! db config video duration publish!)]
          (store/finish! db id (str video) duration
                         (str decision/version " · " (:requests usage) " requests · " (:cached usage 0) " cached"
                              (when-let [tokens (:input_tokens usage)] (str " · " tokens " input tokens"))
                              (when-let [cost (:cost usage)] (str " · $" (format "%.5f" (double cost)))))
                         (recording-markers markers duration (store/capture-end row)))))
      (catch Exception e
        (when (not= (str target) (:playback (store/match-by-id db id)))
          (Files/deleteIfExists (.toPath target)))
        (store/state! db id "error" (or (ex-message e) "Analysis failed.")))
      (finally (when progress (reset! progress nil))))))
