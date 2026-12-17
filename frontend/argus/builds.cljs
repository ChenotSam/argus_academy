(ns argus.builds
  (:require [argus.build-data :as data]
            [argus.abilities :as abilities]
            [argus.build-rules :as rules]
            [argus.roster :as roster]
            [argus.ui :refer [el node on! hide! pressed!]]
            [clojure.string :as str]))

(def plans (atom {}))

(defn portrait [index]
  (doto (node "span" nil "god-tile")
    (-> .-style .-backgroundPosition (set! (roster/position index)))))

(defn button [label handler]
  (doto (node "button" label) (on! "click" handler)))

(defn number-label [n] (/ (js/Math.round (* n 100)) 100))

(defn stat-table [god items level]
  (let [table (node "table")]
    (doseq [cells (cons ["Stat" "Base" "Items" "Total"] (rules/stats god items level))]
      (let [row (node "tr")]
        (doseq [value cells]
          (.append row (if (number? value) (node "td" (number-label value)) (node "th" value))))
        (.append table row)))
    table))

(def categories [["tier3" "Tier III"] ["tier2" "Tier II"] ["tier1" "Tier I"]
                 ["starter" "Starters"] ["relic" "Relics"] ["consumable" "Consumables"]
                 ["item" "Other"]])

(defn icon [item]
  (let [i (first (data/details item))
        pos #(str (* 100 (/ % 15)) "%")]
    (doto (node "span" nil "shop-icon")
      (-> .-style .-backgroundPosition (set! (str (pos (mod i 16)) " " (pos (quot i 16))))))))

(defn tile [item select!]
  (let [price (:cost (rules/catalog item))
        label (str item " · " price " gold")]
    (doto (button nil #(select! item))
      (aset "className" "shop-tile")
      (aset "title" label)
      (.setAttribute "aria-label" label)
      (.append (icon item) (node "span" price)))))

(defn tree! [root item select!]
  (let [parts (last (data/details item))
        branch (node "div" nil "shop-branch")]
    (.append root (tile item select!))
    (when (seq parts)
      (.append root branch)
      (doseq [part parts]
        (let [child (node "div")]
          (.append branch child)
          (tree! child part select!))))))

(defn catalog! [root entries select!]
  (.replaceChildren root)
  (doseq [[category title] categories
          :let [matches (filter #(= category (second %)) entries)]
          :when (seq matches)]
    (let [grid (node "div" nil "shop-tiles")]
      (.append root (node "h4" title) grid)
      (doseq [[item] (sort-by #(nth % 2) matches)]
        (.append grid (doto (tile item select!) (-> .-dataset .-item (set! item)))))))
  (when-not (seq entries) (.append root (node "p" "No matching items.")))
  (set! (.-scrollTop root) 0))

(defn details! [root item items starting? target select! commit!]
  (let [{:keys [cost stats]} (rules/catalog item)
        effects (second (data/details item))
        into-row (node "div" nil "shop-tiles")
        tree (node "div" nil "shop-tree")
        available (rules/purchase-slot items item starting?)
        buy (if (and available target (nil? (items target))
                     (rules/allowed? ((rules/slots starting?) target)
                                     (:category (rules/catalog item)) cost starting?))
              target available)
        sell (first (keep-indexed #(when (= item %2) %1) items))
        actions (node "div" nil "shop-actions")]
    (.replaceChildren root)
    (when-let [upgrades (and (not starting?) (rules/upgrades item))]
      (.append root (node "h4" "Builds into") into-row)
      (doseq [upgrade (sort upgrades)] (.append into-row (tile upgrade select!))))
    (tree! tree item select!)
    (.append root tree (node "h3" item))
    (doseq [[stat amount] stats]
      (let [percent? (str/ends-with? stat " %")]
        (.append root (node "strong" (str "+" amount (when percent? "%") " "
                                         (str/replace stat #" %$" ""))))))
    (doseq [[kind heading] [[:description nil] [:passive "Passive"] [:active "Active"]]
            :let [text (effects kind)]
            :when text]
      (when heading (.append root (node "h4" heading "item-effect")))
      (.append root (node "p" text)))
    (when-not buy
      (.append root (node "small" (cond
                                    (and sell (not= "consumable" (:category (rules/catalog item)))) "Already equipped"
                                    (and starting? (> (+ cost (rules/cost items)) rules/budget)) "Not enough gold"
                                    :else "Sell an item to free a compatible slot"))))
    (.append actions
             (doto (button (str "Buy · " cost) #(commit! (assoc items buy item))) (aset "disabled" (nil? buy)))
             (doto (button "Sell" #(commit! (assoc items sell nil))) (aset "disabled" (nil? sell))))
    (.append root actions)))

(declare edit!)

(def levels (atom {}))
(def titles (atom {}))

(defn current-level [[_ starting? :as key]]
  (get @levels key (if starting? 1 20)))

(defn current-items [index starting?]
  (get @plans [index starting?]
       (rules/empty-build starting?)))

(defn level-bar [key refresh!]
  (let [bar (node "div" nil "build-level")
        level (current-level key)]
    (doseq [[label value] [["1" 1] ["−" (dec level)] [nil level] ["+" (inc level)] ["20" 20]]]
      (.append bar
               (if label
                 (doto (button label #(do (swap! levels assoc key (rules/clamp-level value))
                                          (refresh!)))
                   (aset "disabled" (= level (rules/clamp-level value)))
                   (.setAttribute "aria-label" (case label "−" "Decrease level" "+" "Increase level"
                                                     (str "Set level to " label))))
                 (node "strong" (str "Level " level)))))
    bar))

(defn opening-preview! [editor index]
  (let [items (current-items index true)]
    (when (some identity items)
      (let [preview (button nil #(edit! index true))]
        (set! (.-className preview) "opening-preview")
        (.append preview (node "strong" "Starting build"))
        (doseq [item (remove nil? items)]
          (.append preview (doto (icon item) (aset "title" item) (.setAttribute "aria-label" item))))
        (.append preview (node "span" (str (rules/cost items) " / 1,250 gold")) (node "small" "Edit"))
        (.append editor preview)))))

(defn snapshot [index]
  (mapv (fn [mode] [(current-items index mode) (current-level [index mode])]) [false true]))

(defn valid-save? [saved]
  (and (vector? saved) (= 2 (count saved))
       (every? (fn [[mode entry]]
                 (and (vector? entry) (= 2 (count entry))
                      (rules/valid-plan? (first entry) mode)
                      (integer? (second entry)) (<= 1 (second entry) 20)))
               (map vector [false true] saved))))

(defn save-controls! [bar index starting? god]
  (let [storage-key (str "argus.builds.v1." god)
        panel (node "details" nil "build-saves")
        controls (node "div")
        title (node "input")
        choices (node "select")
        status (node "small")
        read! #(or (js->clj (js/JSON.parse (.getItem js/localStorage storage-key))) {})
        report! #(set! (.-textContent status) %)]
    (set! (.-placeholder title) "Build name")
    (set! (.-maxLength title) 80)
    (set! (.-value title) (get @titles index ""))
    (.setAttribute title "aria-label" "Build name")
    (.setAttribute choices "aria-label" (str "Saved builds for " god))
    (.setAttribute status "role" "status")
    (letfn [(sync! [saves]
              (.replaceChildren choices (js/Option. (str god " builds") ""))
              (doseq [name (sort (keys saves))] (.append choices (js/Option. name name)))
              (set! (.-value choices) (get @titles index "")))
            (save! []
              (try
                (let [name (str/trim (.-value title))
                      saves (read!)]
                  (cond
                    (str/blank? name) (report! "Enter a build name.")
                    (or (not (contains? saves name)) (js/confirm (str "Replace “" name "” for " god "?")))
                    (let [updated (assoc saves name (snapshot index))]
                      (.setItem js/localStorage storage-key (js/JSON.stringify (clj->js updated)))
                      (swap! titles assoc index name)
                      (sync! updated)
                      (report! "Saved both builds and levels in this browser."))))
                (catch :default _ (report! "Unable to save. Check browser storage."))))
            (load! []
              (try
                (let [name (.-value choices)
                      saved (get (read!) name)]
                  (cond
                    (str/blank? name) (report! "Choose a saved build.")
                    (not (valid-save? saved)) (report! "This build is incompatible with the current catalog.")
                    :else
                    (do (doseq [[mode [items level]] (map vector [false true] saved)]
                          (swap! plans assoc [index mode] items)
                          (swap! levels assoc [index mode] level))
                        (swap! titles assoc index name)
                        (edit! index starting?))))
                (catch :default _ (report! "Unable to load this build."))))]
      (.append controls title (button "Save locally" save!) choices (button "Load" load!) status)
      (.append panel (node "summary" (get @titles index "Save / load")) controls)
      (.append bar panel)
      (try (sync! (read!)) (catch :default _ (report! "Browser storage unavailable."))))))

(defn shop! [editor index starting? defaults]
  (let [[god] (roster/gods index)
        key [index starting?]
        entries (filter (fn [[_ category cost]]
                          (some #(rules/allowed? % category cost starting?) (rules/slots starting?)))
                        data/items)
        names (set (map first entries))
        shop (node "div" nil "shop")
        browse (node "div" nil "shop-browse")
        search (node "input")
        filters (node "div" nil "shop-filters")
        tabs (node "div" nil "shop-tabs")
        grid (node "div" nil "shop-list")
        detail (node "div" nil "shop-detail")
        inventory (node "div" nil "shop-inventory")
        stats (node "div" nil "build-grid")
        selected (atom (or (first (keep identity (get @plans key defaults))) (if starting? "Axe" "Alchemist Coat")))
        target (atom nil)
        category (atom nil)
        stat (atom nil)]
    (set! (.-type search) "search")
    (set! (.-placeholder search) "Search for an item")
    (.setAttribute search "aria-label" "Search for an item")
    (.append editor shop)
    (.append shop stats inventory detail browse)
    (.append browse search tabs filters grid)
    (letfn [(select! [item]
              (when (names item)
                (reset! selected item)
                (refresh!)
                (set! (.-scrollTop detail) 0)
                (when (or (neg? (.-top (.getBoundingClientRect detail)))
                          (> (.-bottom (.getBoundingClientRect detail)) (.-innerHeight js/window)))
                  (.scrollIntoView detail #js {:block "nearest"}))))
            (commit! [items] (reset! target nil) (swap! plans assoc key items) (refresh!))
            (refresh! []
              (let [items (get @plans key defaults)
                    spent (rules/cost items)
                    equipped (set items)]
                (doseq [b (array-seq (.querySelectorAll grid "button"))
                        :let [item (.. b -dataset -item)]]
                  (pressed! b (= item @selected))
                  (.toggle (.-classList b) "equipped" (boolean (equipped item))))
                (.replaceChildren inventory (node "h3" "Equipped items"))
                (doseq [[i slot] (map-indexed vector (rules/slots starting?))
                        :let [item (items i)
                              browse! #(do (reset! target i)
                                           (reset! category (case slot "Starter" "starter" "Relic" "relic"
                                                                   "Tier 1 (optional)" "tier1"
                                                                   (when starting? "consumable")))
                                           (reset! stat nil)
                                           (set! (.-value search) "")
                                           (filter-items!)
                                           (.focus search))
                              card (button nil (if item #(select! item) browse!))]]
                  (set! (.-className card) "build-slot")
                  (set! (.-title card) (or item slot))
                  (pressed! card (if @target (= i @target) (= item @selected)))
                  (.append card (if item (icon item) (node "span" "+" "empty-icon"))
                           (node "small" slot)
                           (node "span" (or item "Choose item")))
                  (.append inventory card))
                (.append inventory
                         (node "strong" (if starting? (str (- rules/budget spent) " / 1,250 gold left")
                                            (str spent " gold total")))
                         (button "Clear build" #(commit! defaults)))
                (details! detail @selected items starting? @target select! commit!)
                (.replaceChildren stats (level-bar key refresh!)
                                  (stat-table god items (current-level key))
                                  (node "p" "SmiteBrain OB50 · SMITE 2 Wiki item stats · Additive stats only. Attack speed shows bonus %. Excludes scaling, caps, passives and temporary effects."))))
            (filter-items! []
              (let [term (str/lower-case (str/trim (.-value search)))]
                (catalog! grid (filter (fn [[item kind _ bonuses]]
                                         (and (or (nil? @category) (= kind @category))
                                              (or (nil? @stat) (contains? bonuses @stat))
                                              (str/includes? (str/lower-case item) term))) entries) select!)
                (doseq [[root active] [[tabs @category] [filters @stat]]
                        b (array-seq (.-children root))]
                  (pressed! b (= (or active "") (.-value b))))
                (refresh!)))]
      (doseq [[kind title] (cons [nil "All items"] categories)
              :when (or (nil? kind) (some #(= kind (second %)) entries))]
        (.append tabs (doto (button title #(do (reset! category kind) (filter-items!)))
                        (aset "value" (or kind "")))))
      (doseq [attr (cons nil (sort (set (mapcat #(keys (last %)) entries))))]
        (.append filters (doto (button (or attr "All stats")
                                       #(do (reset! stat (when (not= attr @stat) attr)) (filter-items!)))
                           (aset "value" (or attr "")))))
      (on! search "input" filter-items!)
      (filter-items!))))

(defn ability-stats [title rows]
  (let [wrapper (node "div" nil "ability-stats")
        table (node "table")
        header (node "tr")
        ranks (dec (apply max (map count rows)))]
    (.setAttribute table "aria-label" (str title " by rank"))
    (.append header (node "th" "Stat"))
    (doseq [rank (range 1 (inc ranks))]
      (.append header (node "th" (str rank))))
    (.append table header)
    (doseq [[stat & values] rows]
      (let [row (node "tr")]
        (.append row (node "th" stat))
        (doseq [value (if (= 1 (count values)) (repeat ranks (first values)) values)]
          (.append row (node "td" value)))
        (.append table row)))
    (.append wrapper table)
    wrapper))

(defn ability-icon [index]
  (let [position #(str (* 100 (/ % 24)) "%")]
    (doto (node "span" nil "ability-icon")
      (-> .-style .-backgroundPosition
          (set! (str (position (mod index 25)) " " (position (quot index 25))))))))

(defn ability-entry [[label title effect description icon rows] changed?]
  (let [entry (node "details")
        summary (node "summary")]
    (.append summary (ability-icon icon) (str label " · " title))
    (when changed? (.append summary (node "span" "Aspect" "aspect-tag")))
    (.append entry summary)
    (when (seq effect) (.append entry (node "strong" effect)))
    (doseq [paragraph (str/split description #"\s*•\s*")]
      (.append entry (node "p" paragraph)))
    (when (seq rows) (.append entry (ability-stats title rows)))
    entry))

(defn ability-panel [god]
  (let [panel (node "details" nil "build-abilities")
        entries (node "div")
        {:keys [name description icon changes]} (abilities/aspects god)
        render! (fn [active?]
                  (let [open (mapv #(.-open %) (array-seq (.-children entries)))]
                    (.replaceChildren entries)
                    (doseq [[i ability] (map-indexed vector (abilities/kit god active?))]
                      (let [entry (ability-entry ability (and active? (contains? changes i)))]
                        (set! (.-open entry) (boolean (get open i)))
                        (.append entries entry)))))]
    (.append panel (node "summary" "Abilities"))
    (when name
      (let [toggle (node "button" nil "aspect-toggle")
            note (node "p" description "aspect-note")]
        (.append toggle (ability-icon icon) name)
        (pressed! toggle false)
        (set! (.-hidden note) true)
        (on! toggle "click"
             (fn [_]
               (let [active? (.-hidden note)]
                 (pressed! toggle active?)
                 (set! (.-hidden note) (not active?))
                 (render! active?))))
        (.append panel toggle note)))
    (render! false)
    (.append panel entries)
    panel))

(defn edit! [index starting?]
  (let [[god] (roster/gods index)
        editor (el "build-editor")
        bar (node "div" nil "build-bar")]
    (hide! "build-picker" true)
    (hide! "build-editor" false)
    (.replaceChildren editor bar)
    (.append bar (portrait index) (node "h3" god)
             (button "Change god" #(do (hide! "build-editor" true) (hide! "build-picker" false)
                                       (.focus (el "build-search")))))
    (doseq [[mode title] [[false "Full build"] [true "Starting build"]]]
      (.append bar (doto (button title #(edit! index mode)) (pressed! (= starting? mode)))))
    (save-controls! bar index starting? god)
    (.append editor (ability-panel god))
    (when-not starting? (opening-preview! editor index))
    (shop! editor index starting? (rules/empty-build starting?))
    (.scrollIntoView bar)))

(defn filter! []
  (let [search (str/lower-case (str/trim (.-value (el "build-search"))))
        role (.-value (el "build-role"))
        root (el "build-roster")]
    (.replaceChildren root)
    (doseq [[i [god & roles]] (map-indexed vector roster/gods)
            :when (and (str/includes? (str/lower-case god) search)
                       (or (= role "All") (some #{role} roles)))]
      (.append root (doto (button god #(edit! i false)) (.prepend (portrait i)))))
    (when-not (.-childElementCount root) (.append root (node "p" "No gods found.")))))

(defn init! []
  (doseq [role roster/roles] (.append (el "build-role") (js/Option. role role)))
  (on! "build-search" "input" filter!)
  (on! "build-role" "change" filter!)
  (filter!))
