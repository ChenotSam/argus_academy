(ns argus.shared-test
  (:require [argus.event-rules :as events]
            [argus.match-rules :as matches]
            [argus.time :as time]
            [argus.timeline-rules :as timeline]
            [clojure.test :refer [deftest is]]))

(deftest clock-conversion
  (is (= "00:00.005" (time/frame-time 5)))
  (is (= "1:00:02.003" (time/note-time 3602003 nil)))
  (is (= "60:02" (time/note-time 3602003 0)))
  (is (= -8000 (time/clock-offset "-0:05" 3000)))
  (is (= "−0:04" (time/note-time 4000 -8000)))
  (is (= 0 (time/clock-offset "01:09" 69000)))
  (doseq [s ["1:60" "" "0:5" "12:34:56"]] (is (nil? (time/clock-offset s 0)))))

(deftest marker-labels
  (is (= "Primal Fury secured" (events/event-label {:type "gold-fury" :variant "primal"})))
  (is (= "Tower destroyed · Order, left lane, tier 2"
         (events/event-label {:type "tower" :team "Order" :lane "left" :tier 2})))
  (is (= "Kill · First Blood" (events/event-label {:type "kill" :first_blood true})))
  (is (= "Fire Giant secured" (events/score-label :fire_giant)))
  (is (= "85.0%" (events/percent 0.85))))

(deftest timeline-navigation
  (let [kill {:type "kill" :offset_ms 6000}
        tower {:type "tower" :offset_ms 6000}
        markers [kill tower]
        state {:visible markers :anchor 1000 :selected kill}]
    (is (= 0 (timeline/pre-roll 2000 5)))
    (is (= tower (timeline/adjacent state 1000 1)))
    (is (= kill (timeline/adjacent state 500 1)))
    (is (= tower (timeline/adjacent state 7000 -1)))
    (is (nil? (timeline/adjacent state 1000 -1)))
    (is (= [tower] (:visible (timeline/visible-tracks markers kill "all" #{"Kills"}))))
    (is (nil? (:selected (timeline/visible-tracks markers kill "structure" #{}))))
    (is (= [kill] (:visible (timeline/visible-tracks markers nil "combat" #{}))))))

(deftest timeline-layout
  (let [events (mapv #(hash-map :offset_ms %) [0 30 31 100])]
    (is (= [[10 (subvec events 0 2)] [31 [(events 2)]] [90 [(events 3)]]]
           (timeline/groups events 100 100))))
  (is (= [0 1000 2000] (timeline/ruler-ticks 3000 300)))
  (is (= {:center 50 :fraction 1/4} (timeline/zoom-anchor 400 50 100 400 nil)))
  (is (= 0 (:center (timeline/zoom-anchor 70 50 100 400 0)))))

(deftest library-and-recording
  (is (= {:start? false :stop? true} (matches/capture-controls "recording")))
  (doseq [state ["setup" "blocked"]]
    (is (= {:start? false :stop? false} (matches/capture-controls state))))
  (is (matches/idle? "error"))
  (is (not (matches/idle? "processing")))
  (is (= "Position in analysis queue · 2" (matches/match-status {:state "queued" :queue_position 2})))
  (is (= "Duration 01:30" (matches/match-status {:state "ready" :duration_ms 90000})))
  (is (= "Processing · 1 event detected so far"
         (matches/timeline-status {:state "processing" :incomplete true :markers [{}]
                                   :progress {:stage "analysis"}})))
  (is (= "About 2 min left for analysis."
         (matches/estimate {:position_ms 0 :duration_ms 100 :remaining_ms 90000} false)))
  (is (= "Waiting for a progress update…" (matches/estimate {:stale true} false))))
