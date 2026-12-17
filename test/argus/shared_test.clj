(ns argus.shared-test
  (:require [argus.event-rules :as events]
            [argus.build-rules :as builds]
            [argus.build-data :as data]
            [argus.abilities :as abilities]
            [argus.roster :as roster]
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

(def sample-opening ["Sands of Time" "Gem" "Purification Beads" "Health Potion" "Health Potion" "Mana Potion"])

(deftest build-planning
  (is (not (builds/allowed? "Starter" "starter" 2150 true)))
  (is (not (builds/allowed? "Tier 1 (optional)" "tier3" 900 true)))
  (is (= (set (map first roster/gods)) (set (keys data/gods))))
  (doseq [starting? [true false]
          :let [items (builds/empty-build starting?)]]
    (is (every? nil? items))
    (is (zero? (builds/cost items)))
    (is (builds/valid-plan? items starting?)))
  (let [items sample-opening]
    (is (= 1250 (builds/cost items)))
    (is (builds/available? items 3 "Health Potion" true))
    (is (not (builds/available? items 3 "Health Chalice" true)))
    (is (not (builds/available? ["Gem" nil] 1 "Gem" false))))
  (is (= ["Physical Protection" 20.73 21 (+ 20.73 21)]
         (nth (builds/stats "Achilles" ["Shield" "War Flag"] 1) 2)))
  (is (= ["Health" 2447 0 2447] (first (builds/stats "Achilles" [] 20)))))

(deftest shop-selection
  (let [empty-build (builds/empty-build false)
        opening sample-opening]
    (is (= (set (keys builds/catalog)) (set (keys data/details))))
    (is (every? builds/catalog (mapcat last (vals data/details))))
    (is (= 2 (builds/purchase-slot empty-build "Gem" false)))
    (is (= 0 (builds/purchase-slot empty-build "War Flag" false)))
    (is (= 1 (builds/purchase-slot empty-build "Purification Beads" false)))
    (is (nil? (builds/purchase-slot (assoc empty-build 2 "Gem") "Gem" false)))
    (is (nil? (builds/purchase-slot opening "Health Potion" true)))
    (is (= 3 (builds/purchase-slot (assoc opening 3 nil) "Health Potion" true)))
    (is (nil? (builds/purchase-slot (assoc opening 1 nil) "Sabre" true)))
    (is (= 1 (builds/purchase-slot (assoc opening 1 nil) "Gem" true)))))

(deftest build-levels-and-saves
  (is (= 1 (builds/clamp-level 0)))
  (is (= 20 (builds/clamp-level 21)))
  (is (= ["Health" 755 75 830] (first (builds/stats "Achilles" ["Medallion"] 2))))
  (is (every? (fn [[[god stat] points]]
                (every? (fn [[level value]] (= value (get (builds/base-stats god level) stat))) points))
              data/growth))
  (is (builds/valid-plan? sample-opening true))
  (is (not (builds/valid-plan? (assoc sample-opening 1 "Sabre") true)))
  (is (not (builds/valid-plan? ["Gem"] false))))

(deftest roster-abilities
  (is (= (set (map first roster/gods)) (set (keys abilities/by-god))))
  (doseq [[god entries] abilities/by-god]
    (is (= ["Passive" "1" "2" "3" "Ultimate"] (map first (take 5 entries))) god)
    (doseq [[slot title _ description _ rows] entries]
      (is (every? seq [slot title description]) god)
      (is (every? #(and (<= 2 (count %) 6) (every? seq %)) rows) title)))
  (is (= ["Damage" "100" "155" "210" "265" "320"]
         (-> (abilities/by-god "Achilles") second last first)))
  (is (some #(= "Frostbolt" (second %)) (abilities/by-god "Merlin"))))

(deftest aspect-abilities
  (is (= 85 (count abilities/aspects)))
  (is (= (abilities/kit "Zeus" false) (abilities/kit "Zeus" true)))
  (doseq [[god {:keys [name icon description changes]}] abilities/aspects]
    (let [base (abilities/kit god false)
          active (abilities/kit god true)]
      (is (and (seq base) (seq name) (seq description) (seq changes)) god)
      (is (<= 0 icon 600) god)
      (doseq [[i ability] (map-indexed vector active)]
        (is (= ability (get changes i (get base i))) god)
        (is (seq (nth ability 3)) god))))
  (doseq [[god] roster/gods, active? [false true]
          [_ title _ _ icon] (abilities/kit god active?)]
    (is (<= 0 icon 600) title))
  (is (= "Tenfold Manifestation" (second (nth (abilities/kit "Ravana" true) 4))))
  (is (= "Atlas Basic Attack" (second (last (abilities/kit "Atlas" true))))))

(deftest shop-effects
  (let [effects (map second (vals data/details))]
    (is (= 143 (count (filter :passive effects))))
    (is (= 49 (count (filter :active effects))))
    (is (= 8 (count (filter #(and (:active %) (:passive %)) effects))))
    (is (= 42 (count (filter :description effects))))
    (is (every? #(and (seq %) (every? seq (vals %))) effects)))
  (is (re-find #"45s" (get-in data/details ["Alchemist Coat" 1 :passive])))
  (is (re-find #"0\.5%" (get-in data/details ["Sanguine Lash" 1 :passive])))
  (is (re-find #"75s" (get-in data/details ["Sanguine Lash" 1 :active])))
  (is (= 10 (get-in builds/catalog ["Adroit Ring" :stats "Cooldown Rate"])))
  (is (= 20 (get-in builds/catalog ["Titan's Bane" :stats "Penetration %"]))))
