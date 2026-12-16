(ns argus.tiers
  (:require [argus.roster :as roster]
            [argus.ui :refer [el node query on! focus! pressed! text!]]
            [clojure.string :as str]))

(def board (el "tier-board"))
(def instructions (.-textContent (el "tier-help")))
(def name-input (el "tier-name"))
(def saves-select (el "tier-saves"))
(def draft-key "argus.godTiers")
(def saves-key "argus.namedGodTiers")
(def default-tiers (mapv #(hash-map "id" % "label" %) ["S" "A" "B" "C" "D" "F"]))
(def rows (atom []))
(def selected (atom nil))
(def dragged (atom nil))
(def swap-target (atom nil))
(def role (atom "All"))
(def filters (node "div" nil "role-filters"))
(def pool (node "div" nil "tier-row tier-pool"))
(defn tiles [root] (query root ".god-tile"))
(defn portraits [row] (.querySelector row ".tier-portraits"))
(defn status! [msg] (text! "tier-status" msg))
(defn tier-name [row] (.getAttribute row "aria-label"))

(defn read-storage [k]
  (try (js->clj (js/JSON.parse (.getItem js/localStorage k)))
       (catch :default _ nil)))

(defn snapshot []
  (let [entries (for [[id row] @rows tile (tiles row)] [(.-title tile) id])]
    {:tiers (mapv (fn [[id row]] {:id id :label (tier-name row)}) @rows)
     :ranks (into {} entries)
     :order (mapv first entries)}))

(defn store! [key data]
  (.setItem js/localStorage key (js/JSON.stringify (clj->js data))))

(defn save!
  ([] (save! ""))
  ([msg]
   (try (store! draft-key (assoc (snapshot) :name (str/trim (.-value name-input))))
        (status! msg)
        (catch :default _ (status! (str/trim (str msg " The current board could not be autosaved.")))))))

(defn select! [tile]
  (when-let [old @selected] (pressed! old false))
  (reset! selected tile)
  (when tile (pressed! tile true))
  (doseq [label (query board "input.tier-label")] (set! (.-readOnly label) (boolean tile)))
  (text! "tier-help" (if tile
                       (str "Choose a tier for " (.-title tile)
                            (if (.contains pool tile) "." ", or select another god in the same tier to swap."))
                       instructions)))

(defn filter! []
  (doseq [tile (tiles pool)]
    (set! (.-hidden tile) (and (not= @role "All") (not (.includes (.split (.. tile -dataset -roles) " ") @role)))))
  (doseq [button (query filters "button")] (pressed! button (= @role (.-textContent button)))))

(defn can-swap? [a b]
  (and a b (not= a b) (= (.-parentElement a) (.-parentElement b)) (not (.contains pool a))))

(defn swap-tiles! [a b]
  (let [marker (.createComment js/document "")]
    (.replaceWith a marker)
    (.replaceWith b a)
    (.replaceWith marker b)
    (select! nil)
    (focus! a)
    (save!)))

(defn highlight! [tile]
  (when-let [old @swap-target] (.remove (.-classList old) "swap-target"))
  (reset! swap-target tile)
  (when tile (.add (.-classList tile) "swap-target")))

(defn compare-tiles [a b] (.localeCompare (.-title a) (.-title b) "en"))

(defn move! [tile row]
  (when tile
    (when-not (= row (.closest tile ".tier-row"))
      (let [items (tiles row)
            ordered? (every? (fn [[a b]] (<= (compare-tiles a b) 0)) (partition 2 1 items))
            before (when ordered? (first (filter #(pos? (compare-tiles % tile)) items)))]
        (.insertBefore (portraits row) tile before)
        (set! (.-hidden tile) false)))
    (select! nil)
    (filter!)
    (focus! (if (.-hidden tile) (.querySelector pool ".tier-label") tile))
    (save!)))

(defn init-row! [row title label]
  (.setAttribute row "role" "group")
  (.setAttribute row "aria-label" title)
  (set! (.-className label) "tier-label")
  (.append row label (node "div" nil "tier-portraits"))
  (on! row "click" #(when-not (.closest (.-target %) ".god-tile, .role-filters") (move! @selected row)))
  (on! row "dragover"
       (fn [e]
         (when @dragged
           (.preventDefault e)
           (.add (.-classList row) "drop-target")
           (let [target (.closest (.-target e) ".god-tile")]
             (highlight! (when (can-swap? @dragged target) target))))))
  (on! row "dragleave" #(when-not (.contains row (.-relatedTarget %))
                          (.remove (.-classList row) "drop-target")
                          (highlight! nil)))
  (on! row "drop"
       (fn [e]
         (.preventDefault e)
         (.remove (.-classList row) "drop-target")
         (highlight! nil)
         (let [tile @dragged target (.closest (.-target e) ".god-tile")]
           (reset! dragged nil)
           (if (can-swap? tile target) (swap-tiles! tile target) (move! tile row))))))

(defn add-tier! [id title]
  (let [label (node "input")
        row (node "div" nil "tier-row")]
    (set! (.-value label) title)
    (set! (.-title label) title)
    (set! (.-maxLength label) 32)
    (set! (.-readOnly label) (boolean @selected))
    (.setAttribute label "aria-label" "Tier name")
    (init-row! row title label)
    (on! label "blur"
         (fn []
           (let [previous (tier-name row)
                 value (or (not-empty (str/trim (.-value label))) previous)]
             (set! (.-value label) value)
             (when (not= value previous)
               (set! (.-title label) value)
               (.setAttribute row "aria-label" value)
               (save!)))))
    (on! label "keydown"
         (fn [e]
           (when-not (.-isComposing e)
             (case (.-key e)
               "Enter" (do (.preventDefault e) (if @selected (move! @selected row) (.blur label)))
               "Escape" (do (set! (.-value label) (tier-name row)) (.blur label))
               nil))))
    (.insertBefore board row pool)
    (swap! rows conj [id row])
    label))

(defn apply-ranks! [items ranks order]
  (let [by-name (into {} (map (juxt #(.-title %) identity) items))
        by-id (into {} @rows)]
    (doseq [title (distinct (concat order (map #(.-title %) (sort compare-tiles items))))
            :let [tile (by-name title)] :when tile]
      (.append (portraits (get by-id (get ranks title) pool)) tile)
      (set! (.-hidden tile) false))
    (select! nil)
    (filter!)))

(defn restore! [data]
  (let [items (tiles board)]
    (doseq [[_ row] @rows] (.remove row))
    (reset! rows [])
    (doseq [tier (get data "tiers" default-tiers)] (add-tier! (tier "id") (tier "label")))
    ;; Original saves consisted only of the name-to-tier map.
    (apply-ranks! items (get data "ranks" data) (get data "order"))))

(defn add-tile! [i [title & roles]]
  (let [tile (node "button" nil "god-tile")]
    (set! (.-title tile) title)
    (set! (.. tile -dataset -portrait) i)
    (set! (.. tile -dataset -roles) (str/join " " roles))
    (.setAttribute tile "aria-label" title)
    (pressed! tile false)
    (set! (.. tile -style -backgroundPosition) (roster/position i))
    (on! tile "click" #(if (can-swap? @selected tile) (swap-tiles! @selected tile)
                           (select! (when (not= @selected tile) tile))))
    (set! (.-draggable tile) true)
    (on! tile "dragstart" #(do (reset! dragged tile)
                               (.setData (.-dataTransfer %) "text/plain" title)
                               (set! (.. % -dataTransfer -effectAllowed) "move")))
    (on! tile "dragend" #(do (reset! dragged nil) (highlight! nil)
                             (some-> (.querySelector board ".drop-target") .-classList (.remove "drop-target"))))
    (.append (portraits pool) tile)))

(defn show-saves! [saves title]
  (.replaceChildren saves-select (js/Option. "Choose a saved list" ""))
  (doseq [s (sort #(.localeCompare %1 %2) (keys saves))]
    (.add saves-select (js/Option. s s)))
  (set! (.-value saves-select) (if (contains? saves title) title ""))
  (set! (.-disabled (el "tier-load")) (empty? (.-value saves-select))))

(defn save-list! [e]
  (.preventDefault e)
  (let [title (str/trim (.-value name-input))
        saves (or (read-storage saves-key) {})]
    (if (empty? title)
      (do (status! "Enter a name for your tier list.") (.focus name-input))
      (when (or (not (contains? saves title)) (js/confirm (str "Replace the saved list “" title "”?")))
        (let [updated (assoc saves title (snapshot))]
          (try (store! saves-key updated)
               (set! (.-value name-input) title)
               (show-saves! updated title)
               (save! (str "Saved “" title "” in this browser."))
               (catch :default _ (status! "Could not save the list in this browser."))))))))

(defn load-list! []
  (let [title (.-value saves-select)
        saves (read-storage saves-key)]
    (if-let [data (get saves title)]
      (do (set! (.-value name-input) title)
          (restore! data)
          (save! (str "Loaded “" title "”.")))
      (do (show-saves! saves "") (status! "This saved list is unavailable.")))))

(defn reset-board! []
  (when (or (empty? (:ranks (snapshot))) (js/confirm "Move all gods back to Unranked?"))
    (set! (.-value name-input) "")
    (set! (.-value saves-select) "")
    (set! (.-disabled (el "tier-load")) true)
    (reset! role "All")
    (apply-ranks! (tiles board) {} [])
    (save! "All gods moved to Unranked.")))

(defn export-row [[_ row]]
  (let [ids (mapv #(js/Number (.. % -dataset -portrait)) (tiles row))]
    {:label (tier-name row)
     :color (.-backgroundColor (js/getComputedStyle (.querySelector row ".tier-label")))
     :ids ids :height (* 74 (max 1 (js/Math.ceil (/ (count ids) 12))))}))

(defn render-png [sheet title data]
  (let [canvas (node "canvas")
        ctx (.getContext canvas "2d")
        font "bold 20px system-ui, sans-serif"
        _ (set! (.-font ctx) font)
        label-width (reduce max 70 (map #(+ 24 (js/Math.ceil (.-width (.measureText ctx (:label %))))) data))
        width (+ label-width (* 12 74))]
    (set! (.-width canvas) (+ width 32))
    (set! (.-height canvas) (reduce + 72 (map :height data)))
    (set! (.-fillStyle ctx) "#151719")
    (.fillRect ctx 0 0 (.-width canvas) (.-height canvas))
    (set! (.-fillStyle ctx) "#f4efe6")
    (set! (.-font ctx) "bold 26px system-ui, sans-serif")
    (set! (.-textBaseline ctx) "middle")
    (.fillText ctx title 16 28 width)
    (set! (.-font ctx) font)
    (set! (.-textAlign ctx) "center")
    (doseq [[top {:keys [height color label ids]}] (map vector (reductions + 56 (map :height data)) data)]
      (set! (.-fillStyle ctx) "#222528")
      (.fillRect ctx 16 top width (- height 4))
      (set! (.-fillStyle ctx) color)
      (.fillRect ctx 16 top label-width (- height 4))
      (set! (.-fillStyle ctx) "#151719")
      (.fillText ctx label (+ 16 (/ label-width 2)) (+ top (/ (- height 4) 2)))
      (doseq [[i id] (map-indexed vector ids)]
        (.drawImage ctx sheet (* 70 (mod id 10)) (* 70 (quot id 10)) 70 70
                    (+ 20 label-width (* 74 (mod i 12))) (+ top (* 74 (quot i 12))) 70 70)))
    (js/Promise. (fn [resolve reject]
                   (.toBlob canvas #(if % (resolve %) (reject (js/Error. "PNG encoding failed"))) "image/png")))))

(defn download! [title blob]
  (let [url (js/URL.createObjectURL blob)
        link (node "a")
        filename (-> title (str/replace #"[<>:\"/\\|?*]" "-") (str/replace #"\.+$" ""))]
    (set! (.-href link) url)
    (set! (.-download link) (str (or (not-empty filename) "tier-list") ".png"))
    (.click link)
    (js/setTimeout #(js/URL.revokeObjectURL url) 1000)
    (status! "Tier list PNG ready to download.")))

(defn export! []
  (let [button (el "tier-export")
        title (or (not-empty (str/trim (.-value name-input))) "SMITE 2 God Tier List")
        data (mapv export-row @rows)
        sheet (js/Image.)]
    (set! (.-disabled button) true)
    (set! (.-src sheet) "/gods.png")
    (-> (.decode sheet)
        (.then #(render-png sheet title data))
        (.then #(download! title %))
        (.catch #(status! "Could not export the tier list as a PNG."))
        (.finally #(set! (.-disabled button) false)))))

(defn init! []
  (init-row! pool "Unranked" (node "button" "Unranked"))
  (.append board pool)
  (.setAttribute filters "role" "group")
  (.setAttribute filters "aria-label" "Filter unranked gods by role")
  (.insertBefore pool filters (portraits pool))
  (doseq [r roster/roles]
    (let [button (node "button" r)]
      (on! button "click" #(do (reset! role r) (filter!) (when (some-> @selected .-hidden) (select! nil))))
      (.append filters button)))
  (doseq [[i god] (map-indexed vector roster/gods)] (add-tile! i god))
  (let [draft (read-storage draft-key)]
    (set! (.-value name-input) (get draft "name" ""))
    (restore! draft))
  (let [editor (el "tier-editor")
        input (el "tier-label-input")]
    (on! "tier-add" "click" #(do (set! (.-value input) "") (.setCustomValidity input "") (.showModal editor)))
    (on! "tier-editor-cancel" "click" #(.close editor))
    (on! input "input" #(.setCustomValidity input ""))
    (on! "tier-editor-form" "submit"
         (fn [e]
           (.preventDefault e)
           (if-let [label (not-empty (str/trim (.-value input)))]
             (let [added (add-tier! (.randomUUID js/crypto) label)]
               (.close editor)
               (.focus added)
               (save! (str "Added tier “" label "”.")))
             (do (.setCustomValidity input "Enter a tier name.") (.reportValidity input))))))
  (on! saves-select "change" #(set! (.-disabled (el "tier-load")) (empty? (.-value saves-select))))
  (show-saves! (read-storage saves-key) (.-value name-input))
  (on! "tier-save-form" "submit" save-list!)
  (on! "tier-load" "click" load-list!)
  (on! "tier-reset" "click" reset-board!)
  (on! "tier-export" "click" export!))
