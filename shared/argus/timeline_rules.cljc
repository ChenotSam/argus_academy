(ns argus.timeline-rules
  (:require [argus.event-rules :refer [tracks]]))

(defn clamp [x low high] (max low (min high x)))

(defn pre-roll [offset-ms seconds]
  (max 0 (- offset-ms (* 1000 seconds))))

(defn visible-tracks [markers selected category hidden]
  (let [enabled (filterv (fn [[title cat]]
                           (and (not (contains? hidden title))
                                (or (= category "all") (= category cat)))) tracks)
        types (into #{} (mapcat last enabled))
        visible (filterv #(types (:type %)) markers)
        marker-key (juxt :type :offset_ms)]
    {:enabled enabled :visible visible
     :selected (when selected (first (filter #(= (marker-key %) (marker-key selected)) visible)))}))

(defn adjacent [{:keys [selected anchor visible]} t direction]
  ;; Navigate from the selected event during pre-roll, even for simultaneous events.
  (if (and selected (<= (- anchor 100) t (+ (:offset_ms selected) 250)))
    (get visible (+ (.indexOf visible selected) direction))
    (if (pos? direction)
      (first (filter #(> (:offset_ms %) (inc t)) visible))
      (first (filter #(< (:offset_ms %) (dec t)) (rseq visible))))))

(defn groups [events duration width]
  (reduce (fn [result m]
            (let [x (clamp (* width (/ (:offset_ms m) duration)) 10 (- width 10))
                  [prev ms] (peek result)]
              (if (and prev (< (- x prev) 21))
                (conj (pop result) [prev (conj ms m)])
                (conj result [x [m]]))))
          [] events))

(defn ruler-ticks [duration width]
  (let [ticks [1 2 5 10 15 30 60 120 300 600 900 1800 3600]
        step (* 1000 (or (first (filter #(>= (/ (* % 1000 width) duration) 78) ticks)) 3600))]
    (take-while #(or (zero? %) (>= (- width (* (/ % duration) width)) 60))
                (range 0 duration step))))

(defn zoom-anchor [playhead-x left width lane-width pivot]
  (let [position (- playhead-x left)
        center (or pivot (if (<= 0 position width) position (/ width 2)))]
    {:center center :fraction (/ (+ left center) lane-width)}))
