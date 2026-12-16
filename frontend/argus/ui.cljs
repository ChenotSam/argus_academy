(ns argus.ui
  (:require [argus.event-rules :refer [percent event-label score-label]]
            [argus.time :refer [timestamp frame-time]]))

(defn el [id] (.getElementById js/document id))
(def video (el "video"))
(defn text! [id value] (set! (.-textContent (el id)) value))
(defn hide! [id hidden] (set! (.-hidden (el id)) (boolean hidden)))
(defn node
  ([tag] (.createElement js/document tag))
  ([tag text] (doto (node tag) (aset "textContent" text)))
  ([tag text class] (doto (node tag text) (aset "className" class))))
(defn query [root selector] (array-seq (.querySelectorAll root selector)))
(defn focus! [item] (.focus item #js {:preventScroll true}))
(defn pressed! [button pressed] (.setAttribute button "aria-pressed" (str (boolean pressed))))
(defn on! [target event handler]
  (.addEventListener (if (string? target) (el target) target) event handler))

(defn event-button [{:keys [offset_ms confidence] :as marker} playable]
  (let [button (node "button")]
    (set! (.-disabled button) (not playable))
    (.append button (node "time" (frame-time offset_ms)) (event-label marker))
    (when (js/Number.isFinite confidence)
      (.append button (doto (node "span" (percent confidence) "model-score")
                        (aset "title" "Score for this prediction, not measured accuracy"))))
    (on! button "click" #(set! (.-currentTime video) (/ offset_ms 1000)))
    button))

(defn event-row [{:keys [suppressed scores respawn_seconds] :as marker} playable]
  (let [item (node "li")]
    (.append item (event-button marker playable))
    (when (or (seq suppressed) scores)
      (let [details (node "details")]
        (.append item details)
        (.append details (node "summary" (if (seq suppressed)
                                          (str "Review " (count suppressed) " suppressed during the "
                                               (timestamp (* respawn_seconds 1000)) " respawn timer")
                                          "Compare frame scores")))
        (doseq [{:keys [scores threshold score_offset_ms] :as m} (cons marker suppressed)]
          (when-not (identical? marker m) (.append details (event-button m playable)))
          (when scores
            (let [dl (node "dl")]
              (.append details (node "p" (str "Frame " (frame-time score_offset_ms)
                                              " · Threshold " (percent threshold))) dl)
              (doseq [[k score] (sort-by val > scores)]
                (let [label (score-label k)]
                  (.append dl (node "dt" label)
                           (node "dd" (percent score) (if (>= score threshold) "model-score" ""))))))))))
    item))

;; Keep focused rows and open comparisons mounted across polling updates.
(defn update-rows! [root markers playable reasons]
  (let [row-key (juxt :offset_ms :type)
        existing (into {} (map (juxt #(.-markerKey %) identity) (array-seq (.-children root))))
        wanted (set (map row-key markers))]
    (doseq [[k row] existing :when (not (wanted k))] (.remove row))
    (doseq [[i marker] (map-indexed vector markers)]
      (let [k (row-key marker)
            old (existing k)
            reason (get reasons (:reason marker))
            signature [marker playable reason]
            row (if (= signature (some-> old .-signature)) old
                    (let [item (event-row marker playable)]
                      (set! (.-markerKey item) k)
                      (set! (.-signature item) signature)
                      (when reason (.prepend item (node "small" reason)))
                      (when (some-> old (.querySelector "details") .-open)
                        (when-let [details (.querySelector item "details")] (set! (.-open details) true)))
                      (when old (.replaceWith old item))
                      item))
            before (.item (.-children root) i)]
        (when-not (identical? row before) (.insertBefore root row before))))))
