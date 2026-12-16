(ns argus.build-rules
  (:require [argus.build-data :as data]))

(def budget 1250)
(def catalog (into {} (for [[item category cost stats] data/items]
                        [item {:category category :cost cost :stats stats}])))

(defn cost [items]
  (reduce + 0 (keep #(get-in catalog [% :cost]) items)))

(defn available? [items index item starting?]
  (let [others (assoc items index nil)]
    (and (or (= "consumable" (:category (catalog item)))
             (not (some #{item} others)))
         (or (not starting?) (<= (+ (cost others) (:cost (catalog item))) budget)))))

(defn clamp-level [level] (max 1 (min 20 level)))

(defn base-stats [god level]
  (let [[low high] (data/gods god)
        level (clamp-level level)]
    (zipmap data/attributes
            (map (fn [attr start end]
                   (let [points (get data/growth [god attr] [[1 start] [20 end]])
                         [[a x] [b y]] (first (drop-while #(< (first (second %)) level)
                                                          (partition 2 1 points)))]
                     (cond (= level a) x (= level b) y :else (+ x (* (- y x) (/ (- level a) (- b a)))))))
                 data/attributes low high))))

(defn stats [god items level]
  (let [base (base-stats god level)
        bonus (reduce #(merge-with + %1 (:stats (catalog %2))) {} items)]
    (for [attribute (concat data/attributes (sort (remove base (keys bonus))))
          :let [value (base attribute 0) extra (bonus attribute 0)]]
      [attribute value extra (+ value extra)])))

(defn allowed? [slot category cost starting?]
  (case slot
    "Starter" (and (= category "starter") (or (not starting?) (<= cost budget)))
    "Relic" (= category "relic")
    "Tier 1 (optional)" (= category "tier1")
    (if starting? (= category "consumable") (#{"tier1" "tier2" "tier3" "item"} category))))

(defn slots [starting?]
  (if starting?
    ["Starter" "Tier 1 (optional)" "Relic" "Consumable 1" "Consumable 2" "Consumable 3"]
    (into ["Starter" "Relic"] (map #(str "Item " %) (range 1 7)))))

(defn empty-build [starting?]
  (mapv (constantly nil) (slots starting?)))

(defn purchase-slot [items item starting?]
  (when-let [{:keys [category cost]} (catalog item)]
    (first (keep-indexed
            (fn [i slot]
              (when (and (nil? (items i))
                         (allowed? slot category cost starting?)
                         (available? items i item starting?))
                i))
            (slots starting?)))))

(def upgrades
  (reduce-kv (fn [result item [_ _ parts]]
               (reduce #(update %1 %2 (fnil conj []) item) result (distinct parts)))
             {} data/details))

(defn valid-plan? [items starting?]
  (and (vector? items) (= (count items) (count (slots starting?)))
       (every? (fn [[i item]]
                 (or (nil? item)
                     (when-let [{:keys [category cost]} (catalog item)]
                       (and (allowed? ((slots starting?) i) category cost starting?)
                            (available? items i item starting?)))))
               (map-indexed vector items))))
