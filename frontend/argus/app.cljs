(ns argus.app
  (:require [argus.ui :refer [el video text! hide! node query on! focus! pressed! timestamp
                             percent event-label update-rows!]]
            [argus.timeline :as timeline]
            [argus.tiers :as tiers]
            [argus.draft :as draft]
            [argus.notes :as notes]
            [clojure.string :as str]))

(def model (atom nil))
(def view (atom {:page "library" :origin "all" :library? true}))
(def match-states {
  "starting" "Starting recording" "recording" "Recording" "stopping" "Saving recording"
  "queued" "Queued" "processing" "Analyzing" "ready" "Ready" "error" "Needs attention"
})
(defn selected-match [] (first (filter #(= (:selected @view) (:id %)) (:matches @model))))
(defn display-title [{:keys [title origin]}]
  (or (not-empty title) (if (= origin "recorded") "SMITE 2 recording" "Imported match")))

(defn estimate [{:keys [stale position_ms duration_ms remaining_ms]} converting?]
  (str (cond
         stale "Waiting for a progress update…"
         (>= position_ms duration_ms) "Finishing this step…"
         (nil? remaining_ms) "Measuring processing speed…"
         :else (str (if (< remaining_ms 60000) "Less than a minute"
                        (str "About " (js/Math.round (/ remaining_ms 60000)) " min"))
                    (if converting? " left for playback preparation." " left for analysis.")))
       (when converting? " Event scanning follows.")))

(defn render-progress! [{:keys [stage duration_ms position_ms elapsed_ms requests cached] :as progress}]
  (hide! "processing" (not progress))
  (when progress
    (let [bar (el "stage-progress")
          converting? (= stage "conversion")]
      (text! "stage" (if converting? "Preparing playback"
                         (str "Analyzing match · " (or requests 0) " checked · " (or cached 0) " reused")))
      (set! (.-max bar) (max 1 duration_ms))
      (set! (.-value bar) position_ms)
      (text! "percent" (str (js/Math.floor (/ (* 100 (.-value bar)) (.-max bar))) "%"))
      (text! "position" (str (timestamp position_ms) " of " (timestamp duration_ms)))
      (text! "elapsed" (str (timestamp elapsed_ms) " elapsed"))
      (text! "estimate" (estimate progress converting?)))))

(declare render!)

(defn match-card [{:keys [id thumbnail created state duration_ms] :as match}]
  (let [button (node "button" nil "match-card")
        preview (node "span" nil "match-preview")
        info (node "span" nil "match-info")
        title (display-title match)
        date (.toLocaleDateString (js/Date. created) js/undefined #js {:dateStyle "medium"})]
    (set! (.. button -dataset -matchId) id)
    (on! button "click" #(do (swap! view assoc :selected id :library? false)
                             (render!) (.focus (el "match-title"))))
    (when-let [url (:url thumbnail)]
      (let [image (node "img")]
        (set! (.-loading image) "lazy")
        (set! (.-decoding image) "async")
        (set! (.-alt image) "")
        (on! image "error" #(set! (.-hidden image) true))
        (set! (.-src image) url)
        (.append preview image)))
    (.append preview (doto (node "span" nil "match-play") (.setAttribute "aria-hidden" "true")))
    (when (pos? duration_ms) (.append preview (node "span" (timestamp duration_ms) "match-duration")))
    (.append info (doto (node "strong" title) (aset "title" title))
             (node "span" (str date (when (not= state "ready") (str " · " (match-states state)))) "match-meta"))
    (when-let [event (:event thumbnail)]
      (.append info (node "span" (str (timestamp (:offset_ms thumbnail)) " · " (event-label event)) "match-moment")))
    (.append button preview info)
    (doto (node "li") (.append button))))

(defn render-library! [matches]
  (let [{:keys [origin prior-library]} @view
        visible (if (= origin "all") matches (filterv #(= origin (:origin %)) matches))
        key [origin (count matches) (mapv (juxt :id :title :origin :state :created :duration_ms :thumbnail) visible)]]
    (when (not= key prior-library)
      (swap! view assoc :prior-library key)
      (let [focused (some-> js/document .-activeElement .-dataset .-matchId)
            root (el "matches")]
        (.replaceChildren root)
        (doseq [match visible] (.append root (match-card match)))
        (when focused
          (doseq [card (query root ".match-card") :when (= focused (.. card -dataset -matchId))]
            (focus! card))))
      (hide! "empty" (seq visible))
      (text! "empty" (if (seq matches) "No videos from this source yet."
                         "Import a video or record a match to build your library.")))))

(defn source! [url]
  (when (not= url (.getAttribute video "src"))
    (if url (set! (.-src video) url)
        (do (.removeAttribute video "src") (.load video)))))

(defn render-events! [{:keys [state id error queue_position retryable playable duration_ms
                              incomplete progress markers] :as match} events category]
  (text! "match-title" (display-title match))
  (text! "match-status"
         (case state
           "queued" (str "Position in analysis queue · " queue_position)
           "processing" (if progress "" "Checking recording…")
           (or (not-empty error) (if (= "ready" state) (str "Duration " (timestamp duration_ms))
                                     (str "Status · " state)))))
  (hide! "retry" (not retryable))
  (hide! "remove" (not (#{"ready" "error"} state)))
  (hide! "video" (not playable))
  (source! (when playable (str "/video/" id)))
  (let [total (count markers)
        label (str total " event" (when (not= 1 total) "s"))
        candidates (:tower_review events)]
    (text! "timeline-status"
           (when incomplete
             (if (and (= state "processing") (= "analysis" (:stage progress)))
               (str "Processing · " label " detected so far")
               (str "Partial timeline · " label " detected"))))
    (timeline/update! (:markers events) duration_ms playable)
    (hide! "tower-review" (or (empty? candidates) (not (#{"all" "structure"} category))))
    (text! "tower-summary" (str "Excluded tower predictions (" (count candidates) ")"))
    (update-rows! (el "tower-candidates") candidates playable
                  {"low-score" (str "Below the " (percent (:tower_threshold events)) " tower threshold")
                   "duplicate" "Same team, lane and tier as a stronger prediction"
                   "limit" "Outside the 12 highest-ranked tower predictions"})))

(defn review! [{:keys [id previous progress] :as match}]
  (let [checkbox (el "previous")]
    (when (not= id (:review-id @view))
      (timeline/clear!)
      (swap! view assoc :review-id id)
      (set! (.-checked checkbox) false)
      (.replaceChildren (el "events"))
      (.replaceChildren (el "tower-candidates"))
      (set! (.-open (el "tower-review")) false))
    (notes/render! match)
    (render-progress! progress)
    (hide! "previous-choice" (not previous))
    (when-not previous (set! (.-checked checkbox) false))
    (let [old? (.-checked checkbox)
          category (.-value (el "filter"))
          key [(dissoc match :progress :notes :clock_offset_ms) category old? (:stage progress)]]
      (when (not= key (:prior-review @view))
        (swap! view assoc :prior-review key)
        (render-events! match (if old? previous match) category)))))

(defn render! []
  (let [{:keys [matches capture config_path]} @model
        {:keys [message state]} capture
        match (selected-match)]
    (when-not match (swap! view assoc :library? true))
    (let [{:keys [library? page]} @view
          show? (and library? (= page "library"))]
      (text! "capture" (if (re-find #"(?i)obs" (or message ""))
                         (if (= state "blocked") "Recording blocked. Check your recording software."
                             "Recording unavailable. Check your capture setup.") message))
      (text! "config" config_path)
      (set! (.-disabled (el "start")) (boolean (#{"recording" "blocked" "setup"} state)))
      (set! (.-disabled (el "stop")) (not= state "recording"))
      (hide! "library" (not show?))
      (hide! "review-page" library?)
      (.setAttribute (el "library-toggle") "aria-current" (if show? "page" "false"))
      (render-library! matches)
      (cond
        (not match) (do (timeline/clear!) (swap! view dissoc :prior-review)
                        (source! nil) (.replaceChildren (el "events")))
        (not library?) (review! match)))))

(defn disable-import! [disabled]
  (doseq [id ["import-file" "import"]] (set! (.-disabled (.querySelector (el id) "button")) disabled)))

(defn refresh! []
  (-> (js/fetch "/api/state")
      (.then (fn [response]
               (when-not (.-ok response) (throw (js/Error. "The Argus service is unavailable.")))
               (.json response)))
      (.then (fn [data]
               (reset! model (js->clj data :keywordize-keys true))
               (when-not (:importing @view) (disable-import! false))
               (render!)))))

(defn post! [endpoint body]
  (let [file? (instance? js/File body)
        headers (cond-> {"X-Argus-Token" (:token @model)
                         "Content-Type" (if file? "video/mp4" "application/json")}
                  file? (assoc "X-Argus-File-Name" (js/encodeURIComponent (.-name body))))]
    (-> (js/fetch (str "/api/" endpoint)
                  #js {:method "POST" :headers (clj->js headers)
                       :body (if file? body (js/JSON.stringify (clj->js body)))})
        (.then (fn [response]
                 (.then (.json response)
                        (fn [data]
                          (when-not (.-ok response) (throw (js/Error. (.-error data))))
                          data)))))))

(defn sync-filters! []
  (doseq [button (query (el "library-filters") "button")]
    (pressed! button (= (.. button -dataset -origin) (:origin @view)))))

(defn import! [form endpoint body message]
  (swap! view assoc :importing true)
  (disable-import! true)
  (text! "import-status" message)
  (-> (post! endpoint body)
      (.then (fn [result]
               (.reset form)
               (swap! view assoc :selected (.-id result) :origin "all")
               (sync-filters!)
               (text! "import-status" "Match queued for analysis.")
               (refresh!)))
      (.catch #(text! "import-status" (.-message %)))
      (.finally #(do (swap! view dissoc :importing) (disable-import! false)))))

(defn action! [endpoint data]
  (text! "notice" "")
  (-> (post! endpoint data)
      (.then (fn [result]
               (when-let [id (.-id result)] (swap! view assoc :selected id))
               (refresh!)))
      (.catch #(text! "notice" (.-message %)))))

(defn navigate! [e]
  (when-let [button (.closest (.-target e) "button")]
    (let [page (.getAttribute button "aria-controls")]
      (.pause video)
      (swap! view assoc :page page :library? true)
      (hide! "review-page" true)
      (doseq [item (query (el "sections") "button")]
        (.setAttribute item "aria-current" (if (= item button) "page" "false"))
        (hide! (.getAttribute item "aria-controls") (not= item button)))
      (.focus (el (str page "-title"))))))

(defn submit! [e]
  (.preventDefault e)
  (when (and @model (not (:importing @view)))
    (let [form (.-currentTarget e)]
      (if (= "import-file" (.-id form))
        (let [file (aget (.-files (el "recording-file")) 0)]
          (if (and file (pos? (.-size file)) (re-find #"(?i)\.mp4$" (.-name file)))
            (import! form "import-file" file "Copying the recording to the local library…")
            (text! "import-status" "Choose a nonempty MP4 file.")))
        (import! form "import" {:path (str/trim (.-value (el "path")))} "Checking the recording…")))))

(defn poll! []
  (-> (refresh!)
      (.catch #(text! "capture" (.-message %)))
      (.finally #(js/setTimeout poll! 1500))))

(defn init! []
  (timeline/init!)
  (tiers/init!)
  (draft/init!)
  (notes/init! post! refresh!)
  (on! "sections" "click" navigate!)
  (on! "library-filters" "click"
       (fn [e]
         (when-let [button (.closest (.-target e) "button[data-origin]")]
           (when @model
             (swap! view assoc :origin (.. button -dataset -origin))
             (sync-filters!)
             (render-library! (:matches @model))))))
  (doseq [id ["previous" "filter"]] (on! id "change" #(when @model (render!))))
  (doseq [id ["start" "stop"]] (on! id "click" #(action! id {})))
  (on! "retry" "click" #(action! "retry" {:id (:selected @view)}))
  (on! "remove" "click"
       (fn []
         (when-let [{:keys [created id]} (selected-match)]
           (when (js/confirm (str "Remove the match from " (.toLocaleString (js/Date. created))
                                  " and its timeline and notes from the library? Video files will stay on disk."))
             (action! "remove" {:id id})))))
  (doseq [id ["import-file" "import"]] (on! id "submit" submit!))
  (poll!))

(init!)
