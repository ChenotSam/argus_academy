(ns argus.notes
  (:require [argus.timeline :as timeline]
            [argus.ui :refer [el video frame-time text! hide! node on!]]
            [clojure.string :as str]))

(def body (el "note-body"))
(def role (el "note-role"))
(def state (atom {}))

(defn playhead [] (js/Math.round (* 1000 (.-currentTime video))))

(defn note-time [ms]
  (if-some [offset (:offset @state)]
    (let [game (+ ms offset)
          seconds (quot (js/Math.abs game) 1000)]
      (str (when (neg? game) "−") (quot seconds 60) ":" (.padStart (str (mod seconds 60)) 2 "0")))
    (frame-time ms)))

(defn update-time! []
  (let [{:keys [pinned offset]} @state]
    (text! "note-time" (str (if (nil? offset) "Video " "Game ") (note-time (or pinned (playhead)))))
    (hide! "note-pin" (nil? pinned))))

(defn reset-form! []
  (swap! state dissoc :editing :pinned)
  (set! (.-value body) "")
  (set! (.-disabled role) false)
  (text! "note-status" "")
  (hide! "note-cancel" true)
  (text! "note-save" "Save note")
  (update-time!))

(defn sync-clock! [offset]
  (let [{:keys [id post! refresh!]} @state]
    (-> (post! "clock" {:id id :clock_offset_ms offset})
        (.then #(refresh!))
        (.then #(when (= id (:id @state)) (set! (.-open (el "clock-settings")) false)))
        (.catch #(when (= id (:id @state)) (text! "clock-status" (.-message %)))))))

(defn submit-clock! [e]
  (.preventDefault e)
  (if-not (.-paused video)
    (text! "clock-status" "Pause the video first.")
    (let [s (.-value (el "clock-value"))
          [minutes seconds] (map js/Number (str/split (str/replace s #"^-" "") #":"))
          sign (if (str/starts-with? s "-") -1 1)]
      (sync-clock! (- (* sign 1000 (+ (* 60 minutes) seconds)) (playhead))))))

(defn change! [endpoint data]
  (let [{:keys [post! refresh! id]} @state
        form (el "note-form")
        saving? (= endpoint "note")]
    (set! (.-inert form) true)
    (-> (post! endpoint (assoc data :id id))
        (.then (fn []
                 (when (= id (:id @state))
                   (when (or saving? (= (:editing @state) (:note_id data))) (reset-form!))
                   (text! "note-status" (if saving? "Saved" "Deleted"))
                   (refresh!))))
        (.catch #(when (= id (:id @state)) (text! "note-status" (.-message %))))
        (.finally #(set! (.-inert form) false)))))

(defn submit! [e]
  (.preventDefault e)
  (if-let [value (not-empty (str/trim (.-value body)))]
    (change! "note" {:note_id (:editing @state) :role (.-value role)
                     :offset_ms (or (:pinned @state) (playhead)) :body value})
    (text! "note-status" "Enter a note first.")))

(defn edit! [{:keys [note_id offset_ms] :as note}]
  (when (or (empty? (.-value body)) (= note_id (:editing @state)) (js/confirm "Discard your draft?"))
    (swap! state assoc :editing note_id :pinned offset_ms)
    (set! (.-value role) (:role note))
    (set! (.-disabled role) true)
    (set! (.-value body) (:body note))
    (text! "note-status" "")
    (text! "note-save" "Save changes")
    (hide! "note-cancel" false)
    (update-time!)
    (.focus body)))

(defn add-row! [{:keys [offset_ms note_id] :as note}]
  (let [row (node "li")
        button! (fn [label handler]
                  (let [button (node "button" label)]
                    (on! button "click" handler)
                    (.append row button)))]
    (button! (note-time offset_ms) #(do (timeline/seek! offset_ms)
                                        (.scrollIntoView video #js {:block "nearest"})))
    (button! "Edit" #(edit! note))
    (button! "Delete" #(when (js/confirm "Delete this note?") (change! "delete-note" {:note_id note_id})))
    (.append row (node "p" (:body note)))
    (.append (el (str (:role note) "-notes")) row)))

(defn render! [{:keys [id playable duration_ms clock_offset_ms notes]}]
  (hide! "notes" (not (and playable (pos? duration_ms))))
  (when (not= id (:id @state))
    (swap! state assoc :id id :signature nil)
    (set! (.-open (el "clock-settings")) false)
    (.reset (el "clock-form"))
    (text! "clock-status" "")
    (reset-form!))
  (swap! state assoc :offset clock_offset_ms)
  (update-time!)
  (let [signature [clock_offset_ms notes]]
    (when (not= signature (:signature @state))
      (swap! state assoc :signature signature)
      (doseq [list-id ["player-notes" "coach-notes"]] (.replaceChildren (el list-id)))
      (doseq [note notes] (add-row! note)))))

(defn init! [post! refresh!]
  (swap! state assoc :post! post! :refresh! refresh!)
  (doseq [event ["timeupdate" "pause" "seeked"]] (on! video event update-time!))
  (on! "clock-form" "submit" submit-clock!)
  (on! "clock-reset" "click" #(sync-clock! nil))
  (on! "note-pin" "click" #(do (swap! state dissoc :pinned) (update-time!)))
  (on! "note-cancel" "click" reset-form!)
  (on! body "input" #(do (hide! "note-cancel" (and (nil? (:editing @state)) (empty? (.-value body))))
                         (text! "note-status" "")))
  (on! "note-form" "submit" submit!))
