(ns argus.event-rules
  (:require [clojure.string :as str]))

(def tracks [["Kills" "combat" #{"kill"}]
             ["Deaths" "combat" #{"death"}]
             ["Assists" "combat" #{"assist"}]
             ["Eliminations" "combat" #{"elimination"}]
             ["Structures" "structure" #{"tower" "phoenix"}]
             ["Objectives" "objective" #{"gold-fury" "fire-giant" "pyromancer"}]
             ["Match end" "match" #{"titan"}]])

(def labels {
  "paused" "Game paused" "elimination" "Elimination" "kill" "Kill" "death" "Death" "assist" "Assist" "tower" "Tower destroyed"
  "titan" "Titan destroyed" "phoenix" "Phoenix destroyed" "gold-fury" "Gold Fury secured"
  "fire-giant" "Fire Giant secured" "pyromancer" "Pyromancer secured"
})

(defn event-label [{:keys [variant type first_blood team lane tier]}]
  (let [label (if (and (seq variant) (not= variant "gold"))
                (str (str/upper-case (first variant)) (subs variant 1) " Fury secured")
                (labels type))
        details (remove nil? [(when first_blood "First Blood") team
                              (when lane (str lane " lane")) (when tier (str "tier " tier))])]
    (str label (when (seq details) (str " · " (str/join ", " details))))))

(defn percent [score]
  (let [value (* 100 (or score 0))]
    (str #?(:cljs (.toFixed value 1)
            :clj (String/format java.util.Locale/ROOT "%.1f" (to-array [(double value)]))) "%")))

(defn score-label [k]
  (if (= k :first_blood) "First Blood"
      (get labels (str/replace (name k) "_" "-") (name k))))
