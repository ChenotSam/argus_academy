(ns argus.verifier
  "Developer-only verifier for manually selected SMITE 2 windows."
  (:require [argus.main :as main]
            [argus.decision :as decision]
            [argus.media :as media]
            [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io])
  (:import [javax.imageio ImageIO]))

(def model "legacy-fixture")
(def version "manual-window-v1")

(defn check! [ok message]
  (when-not ok (throw (ex-info message {}))))

(defn ffmpeg-path []
  (let [config (io/file (main/app-home) "config.edn")]
    (or (when (.isFile config) (:ffmpeg (edn/read-string (slurp config))))
        "ffmpeg")))

(defn extract! [video start-ms n dir]
  (check! (and (nat-int? start-ms) (#{1 3 4 5} n)) "Expected nonnegative offset and 1 or 3–5 frames.")
  (let [process (media/process!
                 [(ffmpeg-path) "-nostdin" "-nostats" "-n" "-copyts" "-start_at_zero"
                  "-ss" (str start-ms "ms")
                  "-i" video "-map" "0:v:0" "-an"
                  "-vf" "select='isnan(prev_selected_t)+gte(t-prev_selected_t,0.499999)',settb=1/1000,showinfo,scale=960:-2"
                  "-fps_mode" "passthrough" "-frames:v" n "-q:v" 2 (io/file dir "%02d.jpg")])]
    (try
      (let [log (slurp (.getErrorStream process))
            times (mapv #(parse-long (second %)) (re-seq #"showinfo[^\n]*?\bn:\s*\d+\s+pts:\s*(-?\d+)" log))]
        (check! (zero? (.waitFor process)) (str "Extraction failed. " log))
        (check! (>= (count times) n) "Window extends past the recording.")
        (mapv (fn [i ms]
                (let [id (format "%02d" (inc i))
                      file (str id ".jpg")]
                  (check! (.isFile (io/file dir file)) "Missing frame.")
                  {:id id :file file :video-time-ms ms}))
              (range n) times))
      (finally (.destroyForcibly process)))))

(defn verify! [dir frames]
  (let [responses (mapv #(decision/submit! (ImageIO/read (io/file dir (:file %))) decision/events)
                        frames)
        raw (json/write-str {:detector-version decision/version :decisions responses})]
    (spit (io/file dir "response.json") raw)
    raw))

(defn event [times e]
  (let [{:keys [event_type evidence_frame_id first_blood local_death killer victim]} e]
    (check! (and (= (set (keys e)) #{:event_type :evidence_frame_id :first_blood :local_death :killer :victim})
                 (= "elimination" event_type) (contains? times evidence_frame_id)
                 (every? #(or (nil? %) (boolean? %)) [first_blood local_death])
                 (every? #(or (nil? %) (and (string? %) (re-find #"\S" %))) [killer victim]))
            "Invalid elimination or unknown evidence frame.")
    (into {:event-type :elimination :video-time-ms (times evidence_frame_id)
           :evidence-frame-id evidence_frame_id}
          (remove (comp nil? val))
          {:first-blood? first_blood :local-death? local_death :killer killer :victim victim})))

(defn legacy-result [{:keys [recording-id frames]} raw]
  (let [response (json/read-str raw :key-fn keyword)
        decision (json/read-str (get-in response [:choices 0 :message :content]) :key-fn keyword)
        {:keys [verdict events]} decision
        times (into {} (map (juxt :id :video-time-ms)) frames)
        provenance {:recording-id recording-id :detector-version version
                    :verifier-id (or (:model response) model)}]
    (check! (and (= #{:verdict :events} (set (keys decision)))
                 (#{"confirmed" "rejected" "uncertain"} verdict) (vector? events)
                 (= (= verdict "confirmed") (boolean (seq events))))
            "Invalid verifier verdict or event count.")
    (assoc provenance :verdict (keyword verdict) :usage (:usage response)
           :events (->> events
                        (mapv #(merge provenance (event times %)))
                        (sort-by :video-time-ms)
                        (reduce (fn [out e]
                                  (if (some #(or (= % e)
                                                 (and (:first-blood? %) (:first-blood? e))
                                                 (and (:victim e) (= (:victim %) (:victim e)))) out)
                                    out (conj out e))) [])))))

(defn result [{:keys [frames recording-id] :as manifest} raw]
  (let [{:keys [decisions detector-version]} (json/read-str raw :key-fn keyword)]
    (if-let [responses decisions]
      (do
        (check! (= (count frames) (count responses)) "Expected one decision per frame.")
        (let [legacy? (and (nil? detector-version)
                           (every? #(not (contains? (:answers %) :paused)) responses))
              v2? (= detector-version "liquid/d1.2 · events v2")
              questions (cond-> decision/events
                          (or legacy? v2?) (dissoc :titan)
                          legacy? (dissoc :paused))
              answers (mapv #(decision/parse-answer questions %) responses)
              timeline (reduce (fn [state [frame answer]]
                                 (decision/observe state (:video-time-ms frame) (:scores answer) 0.8))
                               {:markers [] :active {}} (map vector frames answers))
              ids (into {} (map (juxt :video-time-ms :id)) frames)]
          {:recording-id recording-id :detector-version (or detector-version (if legacy? "liquid/d1.2 · events v1" decision/version))
           :verifier-id decision/model
           :usage (mapv :usage answers)
           :events (mapv (fn [{:keys [type offset_ms confidence first_blood]}]
                           (cond-> {:event-type (keyword type) :video-time-ms offset_ms
                                    :evidence-frame-id (ids offset_ms) :confidence confidence}
                             first_blood (assoc :first-blood? true))) (decision/timeline (:markers timeline) nil))}))
      (legacy-result manifest raw))))

(defn -main [command & args]
  (try
    (let [[dir manifest raw]
          (case command
            "analyze-window"
            (let [[video id start frame-count out fixture] args
                  key (System/getenv "OPENROUTER_API_KEY")]
              (check! (and (#{5 6} (count args)) (seq id)) "Expected VIDEO ID START_MS COUNT NEW_DIR [RESPONSE_JSON]")
              (check! (or fixture (seq key)) "Provide a fixture or set OPENROUTER_API_KEY.")
              (check! (.mkdirs (io/file out)) "Choose a new output directory.")
              (let [manifest {:recording-id id :frames (extract! video (parse-long start) (parse-long frame-count) out)}]
                (spit (io/file out "frames.edn") (pr-str manifest))
                [out manifest (if fixture
                                (let [raw (slurp fixture)]
                                  (spit (io/file out "response.json") raw)
                                  raw)
                                (verify! out (:frames manifest)))]))
            "replay"
            (let [[out fixture] args]
              [out (edn/read-string (slurp (io/file out "frames.edn")))
               (slurp (or fixture (io/file out "response.json")))])
            (throw (ex-info "Expected analyze-window or replay." {})))
          decision (result manifest raw)]
      (spit (io/file dir "result.edn") (pr-str decision))
      (prn decision))
    (finally (shutdown-agents))))
