(ns argus.draft-rules
  (:require [argus.roster :as roster]
            [clojure.string :as str]))

(def ban-count 6)
(def game-size 10)
(def turns
  (mapv (fn [i side]
          {:side (if (= side \O) "Order" "Chaos")
           :action (if (< i ban-count) "Ban" "Pick")})
        (range) "OCOCOCOCCOOCCOOC"))

(def initial {:history [] :games [] :editing nil})
(defn name-key [s]
  (-> #?(:clj (java.text.Normalizer/normalize s java.text.Normalizer$Form/NFD)
         :cljs (.normalize s "NFD"))
      str/lower-case
      (str/replace #?(:clj #"[^\p{L}\p{N}]" :cljs (js/RegExp. "[^\\p{L}\\p{N}]" "gu")) "")))

(def portraits (into {} (map-indexed (fn [i [title]] [(name-key title) i]) roster/gods)))
(defn unavailable [{:keys [history games]}] (into #{} (map name-key) (concat history (mapcat identity games))))
(defn target [{:keys [editing]}] (if (some? editing) [:games editing] [:history]))
(defn complete? [state] (= (count turns) (count (:history state))))

(defn next-group [games current]
  (first (for [offset (range 1 (inc (count games)))
               :let [i (mod (+ current offset) (count games))]
               :when (< (count (games i)) game-size)]
           i)))

(defn add-group [{:keys [editing games] :as state}]
  (-> state
      (update :games conj [])
      (assoc :editing (if (and (some? editing) (< (count (games editing)) game-size))
                        editing (count games)))))

(defn choose [{:keys [editing] :as state} title]
  (let [k (name-key title)
        path (target state)
        items (get-in state path)]
    (if (or (empty? k) ((unavailable state) k) (nil? items)
            (>= (count items) (if (some? editing) game-size (count turns))))
      state
      (let [updated (update-in state path conj title)]
        (if (and (some? editing) (= game-size (inc (count items))))
          (assoc updated :editing (next-group (:games updated) editing))
          updated)))))

(defn next-game [{:keys [history games] :as state}]
  (if (complete? state)
    (assoc initial :games (conj games (subvec history 0 ban-count)))
    state))

(defn remove-at [items i] (into (subvec items 0 i) (subvec items (inc i))))
(defn undo [state] (update-in state (target state) #(if (seq %) (pop %) %)))
