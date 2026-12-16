(ns argus.draft
  (:require [argus.draft-rules :as rules]
            [argus.roster :as roster]
            [argus.ui :refer [el node hide! text! on! pressed! query]]
            [clojure.string :as str]))

(def state (atom rules/initial))
(def role (atom "All"))
(def search (el "draft-search"))
(def slots (mapv (fn [_] (node "div" nil "draft-slot")) rules/turns))
(declare render!)

(defn portrait [title]
  (let [icon (node "span" nil "draft-icon")]
    (if-let [i (rules/portraits (rules/name-key title))]
      (set! (.. icon -style -backgroundPosition) (roster/position i))
      (set! (.-textContent icon) (.slice title 0 2)))
    icon))

(defn team! [side]
  (let [team (node "div" nil "draft-team")
        bans (node "div" nil "draft-bans")]
    (.append team (node "h3" side) bans)
    (doseq [[i {:keys [action] :as turn}] (map-indexed vector rules/turns)
            :when (= side (:side turn))]
      (let [slot (slots i)
            n (count (filter #{turn} (take (inc i) rules/turns)))]
        (.append slot (node "small" (str action " " n)) (node "strong"))
        (.append (if (= action "Ban") bans team) slot)))
    (.append (el "draft-board") team)))

(defn set-role! [r]
  (reset! role r)
  (doseq [b (query (el "draft-roles") "button")] (pressed! b (= r (.-textContent b)))))

(defn edit! [i]
  (swap! state assoc :editing i)
  (set-role! "All")
  (set! (.-value search) "")
  (render!)
  (when (some? i)
    (.scrollIntoView (.item (.-children (el "draft-series")) i) #js {:block "nearest"})))

(defn series! [{:keys [games editing]}]
  (let [series (el "draft-series")]
    (.replaceChildren series)
    (doseq [[i game] (map-indexed vector games)]
      (let [row (node "div" nil "fearless-row")
            edit (node "button" (str "Game " (inc i) " · " (count game) "/" rules/game-size))
            rack (node "div" nil "fearless-rack")
            remove-btn (node "button" "Remove")]
        (pressed! edit (= editing i))
        (on! edit "click" #(edit! (when (not= editing i) i)))
        (doseq [j (range rules/game-size)]
          (let [slot (node "button")
                title (get game j)
                label (if title (str "Remove " title) (str "Add a ban from game " (inc i)))]
            (set! (.-title slot) label)
            (.setAttribute slot "aria-label" label)
            (.append slot (if title (portrait title) "+"))
            (on! slot "click" #(do (when title (swap! state update-in [:games i] rules/remove-at j))
                                   (edit! i)))
            (.append rack slot)))
        (on! remove-btn "click"
             #(when (or (empty? game) (js/confirm (str "Remove all fearless bans from game " (inc i) "?")))
                (swap! state update :games rules/remove-at i)
                (edit! nil)))
        (.append row edit rack remove-btn)
        (.append series row)))))

(defn choose! [title]
  (let [before (:editing @state)
        after (:editing (swap! state rules/choose title))]
    (set! (.-value search) "")
    (if (= before after) (render!) (edit! after))))

(defn choice! [root title]
  (let [button (node "button")]
    (set! (.-title button) title)
    (.append button (portrait title) title)
    (on! button "click" #(choose! title))
    (.append root button)))

(defn options! []
  (let [{:keys [games editing]} @state
        root (el "draft-options")
        title (str/trim (.-value search))
        term (rules/name-key title)
        used (rules/unavailable @state)]
    (.replaceChildren root)
    (if (= rules/game-size (count (get games editing)))
      (do (text! "draft-options" "All ten slots are full. Remove a ban or finish editing.")
          (text! "draft-count" ""))
      (do
        (doseq [[god & roles] roster/gods
                :let [k (rules/name-key god)]
                :when (and (or (= "All" @role) (some #{@role} roles))
                           (str/includes? k term) (not (used k)))]
          (choice! root god))
        (text! "draft-count" (str (.-childElementCount root) " of " (count roster/gods) " gods"))
        (when (and (seq term) (not (used term)) (not (contains? rules/portraits term)))
          (choice! root title))
        (when (zero? (.-childElementCount root)) (text! "draft-options" "No available gods match."))))))

(defn turn-label [{:keys [games history editing]}]
  (let [i (count history)
        turn (get rules/turns i)]
    (if (some? editing)
      (str "Game " (inc editing) " · Click a god to add a fearless ban ("
           (count (games editing)) "/" rules/game-size ")")
      (str "Game " (inc (count games)) " · "
           (if turn
             (str "Turn " (inc i) " of " (count rules/turns) " · "
                  (:side turn) " to " (str/lower-case (:action turn)))
             "Draft complete")))))

(defn render! []
  (let [{:keys [games history editing] :as draft} @state
        finished (and (nil? editing) (rules/complete? draft))]
    (series! draft)
    (text! "draft-turn" (turn-label draft))
    (doseq [[i slot] (map-indexed vector slots)]
      (let [active (and (nil? editing) (= i (count history)))
            title (get history i)]
        (.toggle (.-classList slot) "current" active)
        (some-> (.querySelector slot ".draft-icon") .remove)
        (set! (.-textContent (.querySelector slot "strong")) (or title (if active "Up next" "")))
        (when title (.prepend slot (portrait title)))))
    (hide! "draft-done" (nil? editing))
    (hide! "draft-clear" (empty? games))
    (hide! "draft-next" (not finished))
    (set! (.-disabled (el "draft-undo")) (empty? (get-in draft (rules/target draft))))
    (set! (.-disabled (el "draft-reset")) (or (empty? history) (some? editing)))
    (hide! "draft-pool" finished)
    (.toggle (.-classList (el "draft-board")) "complete" finished)
    (when-not finished (options!))))

(defn init! []
  (doseq [side ["Order" "Chaos"]] (team! side))
  (doseq [r roster/roles]
    (let [button (node "button" r)]
      (on! button "click" #(do (set-role! r) (options!)))
      (.append (el "draft-roles") button)))
  (set-role! "All")
  (on! search "input" options!)
  (on! "draft-add" "click" #(edit! (:editing (swap! state rules/add-group))))
  (on! "draft-done" "click" #(edit! nil))
  (on! "draft-next" "click" #(do (swap! state rules/next-game) (edit! nil)))
  (on! "draft-undo" "click" #(do (swap! state rules/undo) (render!)))
  (on! "draft-reset" "click" #(when (js/confirm "Restart this game and keep previous fearless bans?")
                               (swap! state assoc :history []) (edit! nil)))
  (on! "draft-clear" "click" #(when (js/confirm "Clear this draft and all fearless bans?")
                               (reset! state rules/initial) (edit! nil)))
  (render!))
