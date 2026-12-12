(ns argus.media
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [argus.store :as store])
  (:import [java.awt.image BufferedImage DataBufferByte]
           [java.nio.file Files]
           [java.util UUID]
           [java.util.concurrent TimeUnit]
           [javax.imageio ImageIO]))

(defn process! [args]
  (.start (ProcessBuilder. ^java.util.List (mapv str args))))

(defn run-command! [args timeout-seconds]
  (let [process (process! args)
        stdout (future (slurp (.getInputStream process)))
        stderr (future (slurp (.getErrorStream process)))]
    (try
      (.close (.getOutputStream process))
      (when-not (.waitFor process timeout-seconds TimeUnit/SECONDS)
        (throw (ex-info (str (first args) " timed out.") {})))
      (when-not (zero? (.exitValue process))
        (throw (ex-info (str (first args) " failed. " (str/trim @stderr)) {})))
      @stdout
      (finally (.destroyForcibly process)))))

(defn profile [path]
  (let [file (some-> path io/file .getAbsoluteFile)
        profile (edn/read-string (slurp (or file (io/resource "hud.edn"))))]
    (update profile :templates
            (fn [templates]
              (mapv (fn [{:keys [image] :as template}]
                      (let [source (io/file (.getParentFile file) image)
                            bitmap (ImageIO/read source)]
                        (when-not bitmap
                          (throw (ex-info "Unreadable HUD template." {:image image})))
                        (assoc template :bitmap bitmap)))
                    templates)))))

(defn crop [^BufferedImage image [x y width height]]
  (let [w (.getWidth image)
        h (.getHeight image)]
    (.getSubimage image (int (* w x)) (int (* h y))
                  (max 1 (int (* w width))) (max 1 (int (* h height))))))

(defn ocr! [config image region]
  (let [tmp (Files/createTempFile "argus-ocr-" ".png" (make-array java.nio.file.attribute.FileAttribute 0))]
    (try
      (ImageIO/write (crop image region) "png" (.toFile tmp))
      (run-command! [(:tesseract config) tmp "stdout" "-l" "eng" "--psm" "11"] 8)
      (finally (Files/deleteIfExists tmp)))))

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

(defn template-cue? [image {:keys [region bitmap tolerance] :or {tolerance 20}}]
  (and image
       (let [sample (signature (crop image region))
             expected (signature bitmap)]
         (<= (/ (reduce + (map (fn [a b] (abs (- a b))) sample expected)) (alength sample))
             tolerance))))

(defn screen-state
  ([profile text] (screen-state profile text nil))
  ([profile text image]
   (some (fn [[state key]]
           (let [templates (filter #(= state (:state %)) (:templates profile))
                 patterns (key profile)]
             (when (and (or (seq templates) (seq patterns))
                        (or (empty? templates) (some #(template-cue? image %) templates))
                        (every? #(re-find (re-pattern %) text) patterns))
               state)))
         [[:end :end-patterns] [:lobby :lobby-patterns] [:live :start-patterns]])))

(defn event-cues [profile text]
  (into {}
        (for [line (str/split-lines text)
              {:keys [type pattern]} (:rules profile)
              :when (re-find (re-pattern pattern) line)
              :let [team (second (re-find #"(?i)\b(allied|enemy|order|chaos)\b" line))
                    lane (second (re-find #"(?i)\b(left|middle|right) lane\b" line))
                    tier (second (re-find #"(?i)\btier[ -]?([12])\b" line))
                    variant (second (re-find #"(?i)\b(oni|primal|gold) fury\b" line))
                    event (cond-> {:type type}
                            team (assoc :team (str/lower-case team))
                            lane (assoc :lane (str/lower-case lane))
                            tier (assoc :tier tier)
                            variant (assoc :variant (str/lower-case variant)))]]
          [[event (-> line str/lower-case str/trim (str/replace #"\s+" " "))] event])))

(defn observe-events [{:keys [active markers]} offset cues]
  (reduce-kv
   (fn [state key event]
     (let [{:keys [first-ms last-ms hits]}
           (get active key)
           new? (or (nil? last-ms) (> (- offset last-ms) 750))
           run (if new? {:first-ms offset :last-ms offset :hits 1}
                   {:first-ms first-ms :last-ms offset :hits (inc hits)})]
       (cond-> (assoc-in state [:active key] run)
         (= 2 (:hits run)) (update :markers conj
                                   (assoc event :offset_ms (:first-ms run) :confidence 0.8)))))
   {:active (into {} (filter (fn [[_ run]] (<= (- offset (:last-ms run)) 750)) active))
    :markers markers}
   cues))

(defn metadata [config path]
  (json/read-str
   (run-command! [(:ffprobe config) "-v" "error" "-protocol_whitelist" "file,pipe" "-show_streams" "-show_format" "-of" "json" path] 30)
   :key-fn keyword))

(defn make-playback! [config source target]
  (run-command! [(:ffmpeg config) "-nostdin" "-hide_banner" "-loglevel" "error" "-n"
                 "-protocol_whitelist" "file,pipe" "-i" source "-map" "0:v:0" "-map" "0:a:0?" "-c:v" "libx264" "-preset" "veryfast"
                 "-pix_fmt" "yuv420p" "-c:a" "aac" "-fps_mode" "passthrough" "-movflags" "+faststart"
                 "-avoid_negative_ts" "make_zero" target]
        (* 12 60 60)))

(defn scan-video! [config hud video]
  (let [width 1920
        height 1080
        image (BufferedImage. width height BufferedImage/TYPE_BYTE_GRAY)
        pixels (.getData ^DataBufferByte (-> image .getRaster .getDataBuffer))
        timestamps (java.util.concurrent.LinkedBlockingQueue.)
        process (process! [(:ffmpeg config) "-nostdin" "-hide_banner" "-loglevel" "info"
                           "-protocol_whitelist" "file,pipe" "-i" video "-an" "-sn"
                           "-vf" "select=isnan(prev_selected_t)+gte(t-prev_selected_t\\,0.249),showinfo,scale=1920:1080,format=gray"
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
        (loop [results {:active {} :markers []}]
          (let [size (.readNBytes frames pixels 0 (alength pixels))]
            (if (zero? size)
              (do
                (when-not (and (.waitFor process 15 TimeUnit/SECONDS)
                               (zero? (.exitValue process)))
                  (throw (ex-info (str "Video analysis failed. " @diagnostics) {})))
                @stderr
                (vec (sort-by (juxt :offset_ms :type) (:markers results))))
              (let [offset (.poll timestamps 10 TimeUnit/SECONDS)]
                (when-not (and (= size (alength pixels)) offset)
                  (throw (ex-info "FFmpeg returned an incomplete frame or no video timestamp." {})))
                (recur (observe-events results (max 0 offset)
                                       (event-cues hud (ocr! config image (:event-region hud))))))))))
      (finally (.destroyForcibly process)))))

(defn duration-ms [metadata]
  (Math/round (* 1000 (Double/parseDouble (get-in metadata [:format :duration])))))

(defn analyze! [{:keys [config db hud library]} {:keys [id source playback]}]
  (let [target (io/file library (str id "-" (UUID/randomUUID) ".mp4"))
        reuse? (and playback (.isFile (io/file playback)))
        video (if reuse? (io/file playback) target)]
    (store/state! db id "processing" nil)
    (try
      (when-not (and source (.isFile (io/file source)))
        (throw (ex-info "Original recording is missing." {})))
      (when-not reuse? (make-playback! config source video))
      (let [duration (duration-ms (metadata config video))
            original-duration (duration-ms (metadata config source))]
        (when (> (abs (- duration original-duration)) 500)
          (throw (ex-info "Playback duration differs from the original by more than 0.5 seconds." {})))
        (when-not reuse?
          (store/save-playback! db id (str video) duration))
        (let [markers (scan-video! config hud video)]
          (store/finish! db id (str video) duration (:version hud)
                         (filterv #(<= (:offset_ms %) duration) markers))))
      (catch Exception e
        (when (and (not reuse?) (not (:playback (store/match-by-id db id))))
          (Files/deleteIfExists (.toPath target)))
        (store/state! db id "error" (or (ex-message e) "Analysis failed."))))))
