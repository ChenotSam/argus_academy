(ns argus.cache
  (:require [argus.decision :as decision]
            [argus.store :as store]
            [clojure.data.json :as json]
            [clojure.java.io :as io])
  (:import [java.io OutputStream]
           [java.security DigestInputStream MessageDigest]
           [java.time Instant]
           [java.util HexFormat]))

(defn sha256 [source]
  (let [digest (MessageDigest/getInstance "SHA-256")]
    (with-open [in (DigestInputStream. (io/input-stream source) digest)]
      (.transferTo in (OutputStream/nullOutputStream)))
    (.formatHex (HexFormat/of) (.digest digest))))

(defn detector-hash []
  ;; Threshold, grouping rules, FPS and concurrency don't change a frame's answer.
  (sha256 (.getBytes (json/write-str [decision/model decision/version decision/instructions
                                     (into (sorted-map) decision/events)
                                     "noul/jpeg-960x540-letterbox-v1"]) "UTF-8")))

(defn parse-frame [raw]
  (decision/parse-answer decision/events (json/read-str raw :key-fn keyword)))

(defn load-scan [db video fps]
  (let [fingerprint (sha256 video)
        detector (detector-hash)]
    (with-open [conn (store/connection db)]
      (let [rows (store/query conn "SELECT offset_ms,response_json FROM frame_decisions
                                    WHERE video_sha256=? AND detector_sha256=?" fingerprint detector)
            frames (into {} (keep (fn [{:keys [offset_ms response_json]}]
                                    (try [offset_ms (:scores (parse-frame response_json))]
                                         (catch Exception _ nil)))) rows)
            manifest (first (store/query conn "SELECT offsets_json FROM completed_scans
                                  WHERE video_sha256=? AND detector_sha256=? AND fps=?"
                                         fingerprint detector fps))
            offsets (some-> manifest :offsets_json json/read-str)]
        {:db db :video fingerprint :detector detector :fps fps :frames frames
         :complete (when (and (seq offsets) (every? frames offsets)) offsets)}))))

(defn classify! [{:keys [db video detector]} offset image]
  (let [raw (decision/submit-raw! image decision/events)
        answer (parse-frame raw)]
    ;; Commit before the worker returns, even if an earlier frame is still pending.
    (with-open [conn (store/connection db)]
      (store/execute! conn "INSERT OR REPLACE INTO frame_decisions
        (video_sha256,detector_sha256,offset_ms,model,prompt_version,response_json,created)
        VALUES (?,?,?,?,?,?,?)"
                      video detector offset decision/model decision/version raw (str (Instant/now))))
    answer))

(defn complete! [{:keys [db video detector fps]} offsets]
  (with-open [conn (store/connection db)]
    (store/execute! conn "INSERT OR REPLACE INTO completed_scans
       (video_sha256,detector_sha256,fps,offsets_json) VALUES (?,?,?,?)"
                    video detector fps (json/write-str offsets))))
