(ns argus.timeline
  (:require [argus.ui :refer [el video node text! hide! on! focus! pressed! query
                             timestamp frame-time percent event-label update-rows!]]))

(def tracks [["Kills" "combat" #{"kill"}]
             ["Deaths" "combat" #{"death"}]
             ["Assists" "combat" #{"assist"}]
             ["Eliminations" "combat" #{"elimination"}]
             ["Structures" "structure" #{"tower" "phoenix"}]
             ["Objectives" "objective" #{"gold-fury" "fire-giant" "pyromancer"}]
             ["Match end" "match" #{"titan"}]])
(def icons {
    "kill" "M22 2L20 9L10 17L13 20L11 22L7 18L3 22L1 20L5 16L2 13L4 11L7 14L15 4Z"
    "death" "M6 17A9 9 0 1 1 18 17V22H15V19H13V22H11V19H9V22H6ZM5 11a3 3 0 1 0 6 0a3 3 0 1 0 -6 0M13 11a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"
    "assist" "M8 2H16V8H22V16H16V22H8V16H2V8H8Z"
    "elimination" "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0 -20M12 5a7 7 0 1 0 0 14a7 7 0 1 0 0 -14M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0 -8"
    "tower" "M3 2H7V6H10V2H14V6H17V2H21V9L18 11L20 22H14V16H10V22H4L6 11L3 9Z"
    "phoenix" "M12 22L8 16L3 13L7 12L1 8L6 9L1 2L10 8L11 12L12 5L16 4L18 7H15L14 11L23 2L20 9L23 8L17 13L21 12L16 17Z"
    "gold-fury" "M1 3L9 6L12 2L15 6L23 3L21 9L16 10L21 11L18 15H15L12 22L9 15H6L3 11L8 10L3 9ZM9 10L12 15L15 10L12 7Z"
    "fire-giant" "M2 16V10L5 4L7 9L12 0L16 8L20 3L22 11V16L19 15L18 22H6L5 15ZM5 10L10 12V15L5 13ZM19 10L14 12V15L19 13ZM8 17H16V19H8Z"
    "pyromancer" "M1 1Q1 8 5 11L1 10L6 16L7 19L12 23L17 19L18 16L23 10L19 11Q23 8 23 1Q20 6 15 7L12 5L9 7Q4 6 1 1ZM5 11L11 13L10 16L7 15ZM19 11L13 13L14 16L17 15ZM10 18L12 21L14 18Z"
    "titan" "M2 5L8 10L12 2L16 10L22 5L19 17H5ZM5 19H19V22H5Z"
  })
(def viewport (el "viewport"))
(def lanes (el "lanes"))
(def popup (el "cluster"))
(def head (doto (node "div") (aset "id" "playhead")))
(def initial {:duration 0 :zoom 1 :markers [] :visible [] :anchor 0})
(def state (atom initial))
(def hidden-tracks (atom #{}))
(defn clamp [x low high] (max low (min high x)))
(defn now [] (* 1000 (.-currentTime video)))
(defn label [{:keys [offset_ms confidence] :as m}]
  (str (frame-time offset_ms) " · " (event-label m)
       (when (js/Number.isFinite confidence) (str " · " (percent confidence)))))

(defn adjacent [direction]
  (let [{:keys [selected anchor visible]} @state
        t (now)]
    ;; Navigate from the selected event during pre-roll, even for simultaneous events.
    (if (and selected (<= (- anchor 100) t (+ (:offset_ms selected) 250)))
      (get visible (+ (.indexOf visible selected) direction))
      (if (pos? direction)
        (first (filter #(> (:offset_ms %) (inc t)) visible))
        (first (filter #(< (:offset_ms %) (dec t)) (rseq visible)))))))

(defn sync! [follow]
  (let [{:keys [duration zoom]} @state]
    (when (pos? duration)
      (let [t (clamp (now) 0 duration)
            width (.-clientWidth lanes)
            x (* (/ t duration) width)
            left (.-scrollLeft viewport)
            w (.-clientWidth viewport)]
        (set! (.. head -style -left) (str (min x (- width 2)) "px"))
        (text! "clock" (str (timestamp t) " / " (timestamp duration)))
        (set! (.-disabled (el "prev-event")) (not (adjacent -1)))
        (set! (.-disabled (el "next-event")) (not (adjacent 1)))
        (when (and follow (> zoom 1) (not (<= left x (- (+ left w) 2))))
          (set! (.-scrollLeft viewport) (- x (* w 0.25))))))))

(defn inspect! []
  (let [{:keys [selected visible]} @state]
    (hide! "selection-hint" selected)
    (text! "selection-hint" (if (seq visible)
                              "Select an event to review it, or drag across a track to seek."
                              "No events on the visible tracks."))
    (update-rows! (el "events") (when selected [selected]) true nil)
    (doseq [dot (query lanes ".cue")] (pressed! dot (some #{selected} (.-events dot))))))

(defn choose! [marker]
  (when marker
    (let [anchor (max 0 (- (:offset_ms marker) (* 1000 (.-value (el "pre-roll")))))]
      (swap! state assoc :selected marker :anchor anchor)
      (hide! "cluster" true)
      (set! (.-currentTime video) (/ anchor 1000))
      (inspect!)
      (sync! true))))

(defn icon [type]
  (let [svg-node #(.createElementNS js/document "http://www.w3.org/2000/svg" %)
        svg (svg-node "svg")]
    (.setAttribute svg "viewBox" "0 0 24 24")
    (.setAttribute svg "class" (str "event-icon track-" type))
    (.setAttribute svg "aria-hidden" "true")
    (.append svg (doto (svg-node "path")
                   (.setAttribute "d" (icons type))
                   (.setAttribute "fill-rule" "evenodd")))
    svg))

(defn open-group! [dot]
  (let [bounds (.getBoundingClientRect dot)
        grid (.getBoundingClientRect (.-parentElement viewport))]
    (.replaceChildren popup)
    (doseq [m (.-events dot)]
      (let [button (node "button" (label m))]
        (.prepend button (icon (:type m)))
        (on! button "click" #(do (choose! m) (focus! dot)))
        (.append popup button)))
    (hide! "cluster" false)
    (set! (.. popup -style -left) (str (clamp (- (.-left bounds) (.-left grid) 60)
                                              0 (- (.-width grid) (.-offsetWidth popup))) "px"))
    (set! (.. popup -style -bottom) (str (max 0 (- (.-bottom grid) (.-top bounds))) "px"))
    (focus! (.-firstChild popup))))

(defn groups [events duration width]
  (reduce (fn [result m]
            (let [x (clamp (* width (/ (:offset_ms m) duration)) 10 (- width 10))
                  [prev ms] (peek result)]
              (if (and prev (< (- x prev) 21))
                (conj (pop result) [prev (conj ms m)])
                (conj result [x [m]]))))
          [] events))

(defn cue [[x events]]
  (let [m (first events)
        n (count events)
        mixed (some #(not= (:type m) (:type %)) events)
        dot (node "button" (when mixed n) (if mixed "cue multiple mixed" "cue"))]
    (when-not mixed
      (.append dot (icon (:type m)))
      (when (> n 1) (.append dot (node "span" n "cue-count"))))
    (set! (.-events dot) events)
    (set! (.. dot -style -left) (str x "px"))
    (set! (.-title dot) (if (> n 1) (str n " nearby events · " (timestamp (:offset_ms m))) (label m)))
    (.setAttribute dot "aria-label" (.-title dot))
    (on! dot "click" #(if (> n 1) (open-group! dot) (choose! m)))
    dot))

(defn ruler! [ruler duration width]
  (let [ticks [1 2 5 10 15 30 60 120 300 600 900 1800 3600]
        step (* 1000 (or (first (filter #(>= (/ (* % 1000 width) duration) 78) ticks)) 3600))]
    (doseq [ms (range 0 duration step)
            :while (or (zero? ms) (>= (- width (* (/ ms duration) width)) 60))]
      (let [tick (node "span" (timestamp ms))]
        (set! (.. tick -style -left) (str (* 100 (/ ms duration)) "%"))
        (.append ruler tick)))))

(defn draw! []
  (let [{:keys [duration zoom markers selected]} @state]
    (when (and (pos? duration) (pos? (.-clientWidth viewport)))
      (let [scroll (.-scrollLeft viewport)
            category (.-value (el "filter"))
            enabled (filter (fn [[title cat]] (and (not (@hidden-tracks title))
                                                    (or (= category "all") (= category cat)))) tracks)
            types (into #{} (mapcat last enabled))
            visible (filterv #(types (:type %)) markers)
            marker-key (juxt :type :offset_ms)
            names (el "track-names")
            ruler (node "div" nil "ruler")]
        (swap! state assoc :visible visible :selected
               (when selected (first (filter #(= (marker-key %) (marker-key selected)) visible))))
        (hide! "cluster" true)
        (text! "count" (str "(" (count visible) ")"))
        (.replaceChildren names (node "div" "TIME" "ruler-label"))
        (set! (.. lanes -style -width) (str (* 100 zoom) "%"))
        (.replaceChildren lanes ruler)
        (let [width (.-clientWidth lanes)]
          (ruler! ruler duration width)
          (doseq [[title _ kinds] enabled]
            (let [events (filter #(kinds (:type %)) visible)
                  cls (str " track-" (case title "Structures" "tower" "Objectives" "gold-fury" (first kinds)))
                  lane (node "div" nil (str "lane" cls))]
              (.append names (doto (node "div" title (str "track-name" cls))
                               (.append (node "span" (count events)))))
              (.append lanes lane)
              (doseq [group (groups events duration width)] (.append lane (cue group))))))
        (.append lanes head)
        (set! (.-scrollLeft viewport) scroll)
        (inspect!)
        (sync! false)))))

(defn zoom! [value pivot]
  (let [duration (:duration @state)]
    (when (pos? duration)
      (let [w (.-clientWidth viewport)
            left (.-scrollLeft viewport)
            pos (- (* (/ (now) duration) (.-clientWidth lanes)) left)
            center (or pivot (if (<= 0 pos w) pos (/ w 2)))
            fraction (/ (+ left center) (.-clientWidth lanes))
            zoom (clamp value 1 64)]
        (swap! state assoc :zoom zoom)
        (text! "zoom-fit" (str zoom "×"))
        (set! (.-disabled (el "zoom-out")) (= zoom 1))
        (set! (.-disabled (el "zoom-in")) (= zoom 64))
        (draw!)
        (set! (.-scrollLeft viewport) (- (* fraction (.-clientWidth lanes)) center))))))

(defn seek! [ms]
  (swap! state assoc :anchor js/Infinity)
  (set! (.-currentTime video) (/ (clamp ms 0 (:duration @state)) 1000))
  (sync! true))

(defn scrub! [e]
  (let [rect (.getBoundingClientRect lanes)]
    (seek! (* (:duration @state) (/ (- (.-clientX e) (.-left rect)) (.-width rect))))))

(defn clear! []
  (reset! state initial)
  (set! (.-scrollLeft viewport) 0)
  (hide! "cluster" true)
  (hide! "editor" true))

(defn update! [markers duration playable]
  (if (and playable (pos? duration))
    (let [fresh (zero? (:duration @state))]
      (swap! state assoc :markers markers :duration duration)
      (hide! "editor" false)
      (if fresh (zoom! 1 nil) (draw!)))
    (clear!)))

(def menu (el "track-menu"))
(defn keydown! [e]
  (let [target (.-target e)
        key (.toLowerCase (.-key e))
        zoom (:zoom @state)]
    (when (= key "escape")
      (hide! "cluster" true)
      (set! (.-open menu) false))
    (when-not (or (.-hidden (el "review-page")) (zero? (:duration @state))
                  (not (.-closest target)) (.-altKey e) (.-ctrlKey e) (.-metaKey e)
                  (.closest target "input, select, textarea, [contenteditable], video")
                  (and (= key " ") (.closest target "button,summary")))
      (when (#{" " "arrowleft" "arrowright" "+" "=" "-" "f"} key)
        (.preventDefault e)
        (case key
          " " (if (.-paused video) (.play video) (.pause video))
          ("arrowleft" "arrowright")
          (let [d (if (= key "arrowleft") -1 1)]
            (if (.-shiftKey e) (choose! (adjacent d)) (seek! (+ (now) (* d 5000)))))
          ("+" "=") (zoom! (* zoom 2) nil)
          "-" (zoom! (/ zoom 2) nil)
          "f" (if (.-fullscreenElement js/document) (.exitFullscreen js/document)
                  (.requestFullscreen video)))))))

(defn init! []
  (doseq [[title] tracks]
    (let [option (node "label" title)
          box (node "input")]
      (set! (.-type box) "checkbox")
      (set! (.-checked box) true)
      (on! box "change" #(do (swap! hidden-tracks (if (.-checked box) disj conj) title) (draw!)))
      (.prepend option box)
      (.append (el "track-options") option)))
  (on! lanes "pointerdown"
       (fn [e]
         (when (and (zero? (.-button e)) (not (.closest (.-target e) "button")) (pos? (:duration @state)))
           (.setPointerCapture lanes (.-pointerId e))
           (swap! state assoc :dragging true)
           (scrub! e))))
  (on! lanes "pointermove" #(when (:dragging @state) (scrub! %)))
  (on! lanes "lostpointercapture" #(swap! state dissoc :dragging))
  (.addEventListener viewport "wheel"
    (fn [e]
      (let [dy (.-deltaY e)
            target (* (:zoom @state) (if (neg? dy) 2 0.5))]
        (when-not (or (.-ctrlKey e) (.-metaKey e) (.-shiftKey e) (zero? dy)
                      (> (js/Math.abs (.-deltaX e)) (js/Math.abs dy)) (not (<= 1 target 64)))
          (.preventDefault e)
          (zoom! target (- (.-clientX e) (.-left (.getBoundingClientRect viewport)))))))
    #js {:passive false})
  (on! viewport "scroll" #(hide! "cluster" true))
  (on! "prev-event" "click" #(choose! (adjacent -1)))
  (on! "next-event" "click" #(choose! (adjacent 1)))
  (on! "zoom-in" "click" #(zoom! (* 2 (:zoom @state)) nil))
  (on! "zoom-out" "click" #(zoom! (/ (:zoom @state) 2) nil))
  (on! "zoom-fit" "click" #(zoom! 1 nil))
  (on! video "timeupdate" #(sync! (not (or (.-paused video) (:dragging @state)))))
  (on! video "seeked" #(sync! (not (:dragging @state))))
  (on! video "loadedmetadata" #(sync! false))
  (.observe (js/ResizeObserver. draw!) viewport)
  (on! js/document "pointerdown"
       (fn [e]
         (when-not (.contains menu (.-target e)) (set! (.-open menu) false))
         (when-not (.contains popup (.-target e)) (hide! "cluster" true))))
  (on! js/document "keydown" keydown!))
