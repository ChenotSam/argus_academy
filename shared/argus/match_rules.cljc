(ns argus.match-rules
  (:require [argus.time :refer [timestamp]]))

(def match-states {
  "starting" "Starting recording" "recording" "Recording" "stopping" "Saving recording"
  "queued" "Queued" "processing" "Analyzing" "ready" "Ready" "error" "Needs attention"
})

(defn display-title [{:keys [title origin]}]
  (or (not-empty title) (if (= origin "recorded") "SMITE 2 recording" "Imported match")))

(defn estimate [{:keys [stale position_ms duration_ms remaining_ms]} converting?]
  (str (cond
         stale "Waiting for a progress update…"
         (>= position_ms duration_ms) "Finishing this step…"
         (nil? remaining_ms) "Measuring processing speed…"
         :else (str (if (< remaining_ms 60000) "Less than a minute"
                        (str "About " (quot (+ remaining_ms 30000) 60000) " min"))
                    (if converting? " left for playback preparation." " left for analysis.")))
       (when converting? " Event scanning follows.")))

(defn idle? [state] (contains? #{"ready" "error"} state))

(defn capture-controls [state]
  {:start? (not (contains? #{"recording" "blocked" "setup"} state))
   :stop? (= state "recording")})

(defn match-status [{:keys [state queue_position progress error duration_ms]}]
  (case state
    "queued" (str "Position in analysis queue · " queue_position)
    "processing" (if progress "" "Checking recording…")
    (or (not-empty error) (if (= "ready" state) (str "Duration " (timestamp duration_ms))
                              (str "Status · " state)))))

(defn timeline-status [{:keys [markers incomplete state progress]}]
  (when incomplete
    (let [total (count markers)
          label (str total " event" (when (not= 1 total) "s"))]
      (if (and (= state "processing") (= "analysis" (:stage progress)))
        (str "Processing · " label " detected so far")
        (str "Partial timeline · " label " detected")))))
