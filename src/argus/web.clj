(ns argus.web
  (:require [argus.match-rules :as matches]
            [argus.media :as media]
            [argus.decision :as decision]
            [argus.store :as store]
            [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.io IOException RandomAccessFile]
           [java.net InetAddress InetSocketAddress URLDecoder]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util LinkedHashMap UUID]
           [java.util.concurrent Executors Semaphore]))

(defn header [^HttpExchange exchange name]
  (.getFirst (.getRequestHeaders exchange) name))

(defn send-bytes! [^HttpExchange exchange status mime ^bytes body]
  (.set (.getResponseHeaders exchange) "Content-Type" mime)
  (.sendResponseHeaders exchange status (alength body))
  (with-open [out (.getResponseBody exchange)] (.write out body)))

(defn json! [exchange status value]
  (send-bytes! exchange status "application/json; charset=utf-8"
               (.getBytes (json/write-str value) StandardCharsets/UTF_8)))

(defn byte-range [value size]
  (when (pos? size)
    (if (nil? value)
      [0 (dec size)]
      (when-let [[_ left right] (re-matches #"bytes=(\d*)-(\d*)" value)]
        (let [start (parse-long left)
              end (parse-long right)]
          (cond
            (and (empty? left) end (pos? end)) [(max 0 (- size end)) (dec size)]
            (and start (< start size) (or (empty? right) (and end (>= end start))))
            [start (min (dec size) (or end (dec size)))]))))))

(defn serve-video! [^HttpExchange exchange playback]
  (let [file (some-> playback io/file)]
    (if-not (and file (.isFile file))
      (json! exchange 404 {:error "Playback file was not found."})
      (with-open [media (RandomAccessFile. file "r")]
        (let [size (.length media)
              range-value (header exchange "Range")
              headers (.getResponseHeaders exchange)]
          (.set headers "Accept-Ranges" "bytes")
          (if-let [[start end] (byte-range range-value size)]
            (let [length (inc (- end start))
                  buffer (byte-array 65536)]
              (.set headers "Content-Type" "video/mp4")
              (when range-value
                (.set headers "Content-Range" (str "bytes " start "-" end "/" size)))
              (.sendResponseHeaders exchange (if range-value 206 200) length)
              (.seek media start)
              (with-open [out (.getResponseBody exchange)]
                (loop [remaining length]
                  (when (pos? remaining)
                    (let [chunk (int (min remaining (alength buffer)))]
                      (.readFully media buffer 0 chunk)
                      (.write out buffer 0 chunk)
                      (recur (- remaining chunk)))))))
            (do (.set headers "Content-Range" (str "bytes */" size))
                (.sendResponseHeaders exchange 416 -1))))))))

(def assets
  {"/" ["index.html" "text/html; charset=utf-8"]
   "/gods.png" ["gods.png" "image/png"]
   "/items.png" ["items.png" "image/png"]
   "/abilities.png" ["abilities.png" "image/png"]
   "/academy.js" ["academy.js" "text/javascript; charset=utf-8"]
   "/style.css" ["style.css" "text/css; charset=utf-8"]})

(defn post-body [^HttpExchange exchange]
  (let [data (.readNBytes (.getRequestBody exchange) 65537)]
    (when (> (alength data) 65536)
      (throw (ex-info "Request is too large." {})))
    (json/read-str (String. data StandardCharsets/UTF_8) :key-fn keyword)))

(defn match-title [{:keys [title source capture_directory]}]
  (or title
      (when (and source (not capture_directory))
        (let [name (.getName (io/file source))]
          (when-not (re-matches #"import-\d+\.mp4" name)
            (str/replace name #"(?i)\.mp4$" ""))))
      (matches/display-title {:origin (if capture_directory "recorded" "imported")})))

(defn thumbnail-details [{:keys [id duration_ms playback source]} markers]
  (when (or playback source)
    (let [event (first markers)
          offset (or (:offset_ms event) (min 15000 (quot (or duration_ms 0) 10)))]
      (cond-> {:url (str "/thumbnail/" id "/" offset) :offset_ms offset}
        event (assoc :event (select-keys event [:type :first_blood :variant :team :lane :tier]))))))

(defn public-match [row development-mode?]
  (-> row
      (assoc :playable (boolean (:playback row))
             :retryable (and (true? development-mode?)
                             (boolean (:source row))
                             (matches/idle? (:state row)))
             :title (match-title row)
             :origin (if (:capture_directory row) "recorded" "imported"))
      (dissoc :capture_directory :source :playback :preview :capture_end)))

(defn library-state [db progress & [config]]
  (let [rows (store/matches db)
        sample (some-> progress deref)
        queued (reverse (filter #(= "queued" (:state %)) rows))
        positions (zipmap (map :id queued) (iterate inc 1))]
    (mapv (fn [{:keys [id state preview detector markers] :as row}]
            (let [current (or preview row)
                  timeline (decision/review-timeline (:markers current) config)]
              (cond-> (assoc (merge (public-match row (:development-mode? config)) timeline)
                             :thumbnail (thumbnail-details row (:markers timeline)))
                preview (assoc :incomplete true :detector (:detector preview))
                (and preview detector)
                (assoc :previous (assoc (decision/review-timeline markers config) :detector detector))
                (= state "queued") (assoc :queue_position (positions id))
                (and (= state "processing") (= id (:id sample)))
                (assoc :progress (media/progress-at sample (media/now-ms))))))
          rows)))

(defn queue-import [db config path & [title]]
  (if-let [error (media/import-error config path)]
    [400 {:error error}]
    [202 {:id (store/create! db "queued" path nil title)}]))

(defn uploaded-title [exchange]
  (when-let [encoded (header exchange "X-Argus-File-Name")]
    (try
      (let [title (-> (URLDecoder/decode encoded StandardCharsets/UTF_8)
                      (str/split #"[/\\]") last
                      (str/replace #"(?i)\.mp4$" "")
                      (str/replace #"[\p{Cntrl}]" " ")
                      str/trim)]
        (when-not (str/blank? title) (subs title 0 (min 200 (count title)))))
      (catch IllegalArgumentException _ nil))))

(defn import-video-file [{:keys [db config library]} ^HttpExchange exchange]
  (let [length (some-> (header exchange "Content-Length") parse-long)]
    (cond
      (not (and length (pos? length)))
      [400 {:error "Choose a nonempty MP4 file."}]

      (> length (.getUsableSpace (io/file library)))
      [507 {:error "There is not enough disk space for the library copy."}]

      :else
      (let [target (Files/createTempFile (.toPath (io/file library))
                                         "import-" ".mp4" (make-array FileAttribute 0))
            queued? (volatile! false)]
        (try
          (let [copied (with-open [in (.getRequestBody exchange)
                                   out (Files/newOutputStream target (make-array java.nio.file.OpenOption 0))]
                         (.transferTo in out))]
            (if (= length copied)
              (let [[status result] (queue-import db config (str (.toAbsolutePath target))
                                                  (uploaded-title exchange))]
                (vreset! queued? (= status 202))
                [status result])
              [400 {:error "The video copy was incomplete. Try again."}]))
          (catch IOException _
            [500 {:error "Could not finish copying the video to the match library."}])
          (finally
            (when-not @queued? (Files/deleteIfExists target))))))))

(defn post! [{:keys [db command config] :as app} exchange uri]
  (case uri
    "/api/import-file"
    (let [[status result] (import-video-file app exchange)]
      (json! exchange status result))

    "/api/import"
    (let [input (:path (post-body exchange))
          file (when (string? input) (io/file input))]
      (if (and file (.isAbsolute file) (.isFile file) (.canRead file))
        (let [[status result] (queue-import db config (.getCanonicalPath file))]
          (json! exchange status result))
        (json! exchange 400 {:error "Enter the absolute path to a readable local video."})))

    "/api/clock"
    (let [{:keys [id clock_offset_ms] :as data} (post-body exchange)]
      (if (and (string? id) (contains? data :clock_offset_ms)
               (or (nil? clock_offset_ms) (int? clock_offset_ms))
               (store/set-clock! db id clock_offset_ms))
        (json! exchange 200 {:saved true})
        (json! exchange 400 {:error "Could not update the match clock."})))

    "/api/note"
    (let [{:keys [id note_id role offset_ms body] :as note} (post-body exchange)]
      (cond
        (not (and (string? id) (or (nil? note_id) (pos-int? note_id))
                  (#{"player" "coach"} role) (nat-int? offset_ms)
                  (string? body) (not (str/blank? body)) (<= (count body) 4000)))
        (json! exchange 400 {:error "Check the note, role and timestamp."})
        (store/save-note! db (update note :body str/trim))
        (json! exchange 200 {:saved true})
        :else (json! exchange 409 {:error "Check the match, note and video duration."})))

    "/api/delete-note"
    (let [{:keys [id note_id]} (post-body exchange)]
      (if (and (string? id) (pos-int? note_id) (store/delete-note! db id note_id))
        (json! exchange 200 {:removed true})
        (json! exchange 409 {:error "This note is no longer available."})))

    "/api/remove"
    (let [id (:id (post-body exchange))]
      (if (and (string? id) (store/remove-match! db id))
        (json! exchange 200 {:removed true})
        (json! exchange 409 {:error "This match is busy or has already been removed."})))

    "/api/retry"
    (if (true? (:development-mode? config))
      (let [id (:id (post-body exchange))]
        (if (and (string? id) (store/retry! db id))
          (json! exchange 202 {:id id})
          (json! exchange 409 {:error "This match cannot be queued for analysis."})))
      (json! exchange 403 {:error "Running analysis again requires development mode."}))

    ("/api/start" "/api/stop")
    (if (compare-and-set! command nil (if (= uri "/api/start") :start :stop))
      (json! exchange 202 {:queued true})
      (json! exchange 409 {:error "A capture command is already queued."}))

    (json! exchange 404 {:error "Page not found."})))

(defn thumbnail-bytes [{:keys [config ^LinkedHashMap thumbnails ^Semaphore thumbnail-workers]} file offset]
  (let [key [(.getPath file) (.lastModified file) (.length file) offset]
        pending (locking thumbnails
                  (or (.get thumbnails key)
                      (let [result (delay
                                     (.acquire thumbnail-workers)
                                     (try
                                       (let [bytes (media/thumbnail! config (.getPath file) offset)]
                                         (when (pos? (alength ^bytes bytes)) bytes))
                                       (catch Exception _ nil)
                                       (finally (.release thumbnail-workers))))]
                        (when (>= (.size thumbnails) 128)
                          (let [entries (.iterator (.keySet thumbnails))]
                            (.next entries)
                            (.remove entries)))
                        (.put thumbnails key result)
                        result)))]
    @pending))

(defn serve-thumbnail! [{:keys [db] :as app} exchange id offset]
  (let [{:keys [playback source duration_ms]} (store/match-by-id db id)
        file (some (fn [path] (when (and path (.isFile (io/file path))) (io/file path)))
                   [playback source])]
    (if-let [bytes (when (and file (<= offset (or duration_ms 0)))
                     (thumbnail-bytes app file offset))]
      (send-bytes! exchange 200 "image/jpeg" bytes)
      (json! exchange 404 {:error "Preview unavailable."}))))

(defn route! [{:keys [db status token port config-path] :as app} ^HttpExchange exchange]
  (let [uri (.getPath (.getRequestURI exchange))
        [_ thumbnail-id offset] (re-matches #"/thumbnail/([0-9a-f-]{36})/(\d{1,12})" uri)
        method (.getRequestMethod exchange)]
    (cond
      (not= (str "127.0.0.1:" port) (header exchange "Host"))
      (json! exchange 403 {:error "Use the local Argus Academy address."})

      (= method "POST")
      (if (= token (header exchange "X-Argus-Token"))
        (post! app exchange uri)
        (json! exchange 403 {:error "Reload Argus Academy before submitting changes."}))

      (not= method "GET")
      (json! exchange 405 {:error "Method not allowed."})

      (= uri "/api/state")
      (json! exchange 200 {:token token :capture @status :config_path config-path
                           :matches (library-state db (:progress app) (:config app))})

      (re-matches #"/video/[0-9a-f-]{36}" uri)
      (serve-video! exchange (:playback (store/match-by-id db (subs uri 7))))

      thumbnail-id (serve-thumbnail! app exchange thumbnail-id (parse-long offset))

      (contains? assets uri)
      (let [[resource mime] (assets uri)]
        (with-open [in (io/input-stream (io/resource (str "public/" resource)))]
          (send-bytes! exchange 200 mime (.readAllBytes in))))

      :else (json! exchange 404 {:error "Page not found."}))))

(defn start-server! [app port]
  (let [server (HttpServer/create (InetSocketAddress. (InetAddress/getByName "127.0.0.1") port) 32)
        executor (Executors/newVirtualThreadPerTaskExecutor)
        app (assoc app :port (.getPort (.getAddress server)) :token (str (UUID/randomUUID))
                   :thumbnails (LinkedHashMap. 16 0.75 true) :thumbnail-workers (Semaphore. 2))]
    (.createContext server "/"
                    (reify HttpHandler
                      (handle [_ exchange]
                        (try
                          (doto (.getResponseHeaders exchange)
                            (.set "Cache-Control" "no-store")
                            (.set "X-Content-Type-Options" "nosniff")
                            (.set "Content-Security-Policy" "default-src 'self'; frame-ancestors 'none'"))
                          (route! app exchange)
                          (catch java.io.IOException _ nil)
                          (catch Exception _
                            (when (= -1 (.getResponseCode exchange))
                              (json! exchange 400 {:error "The request could not be processed."})))
                          (finally (.close exchange))))))
    (.setExecutor server executor)
    (.start server)
    {:server server :executor executor :port (:port app)}))
