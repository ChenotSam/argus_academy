(ns argus.ui
  (:require [clojure.string :as str]))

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

(def labels {
  "paused" "Game paused" "elimination" "Elimination" "kill" "Kill" "death" "Death" "assist" "Assist" "tower" "Tower destroyed"
  "titan" "Titan destroyed" "phoenix" "Phoenix destroyed" "gold-fury" "Gold Fury secured"
  "fire-giant" "Fire Giant secured" "pyromancer" "Pyromancer secured"
})

(defn timestamp [ms]
  (let [seconds (quot ms 1000)
        hours (quot seconds 3600)
        pad #(.padStart (str (mod % 60)) 2 "0")]
    (str (when (pos? hours) (str hours ":")) (pad (quot seconds 60)) ":" (pad seconds))))

(defn frame-time [ms] (str (timestamp ms) "." (.padStart (str (mod ms 1000)) 3 "0")))
(defn percent [score] (str (.toFixed (* 100 score) 1) "%"))

(defn event-label [{:keys [variant type first_blood team lane tier]}]
  (let [label (if (and (seq variant) (not= variant "gold"))
                (str (str/upper-case (first variant)) (subs variant 1) " Fury secured")
                (labels type))
        details (remove nil? [(when first_blood "First Blood") team
                              (when lane (str lane " lane")) (when tier (str "tier " tier))])]
    (str label (when (seq details) (str " · " (str/join ", " details))))))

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
                (let [label (if (= k :first_blood) "First Blood"
                                (get labels (str/replace (name k) "_" "-") (name k)))]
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
