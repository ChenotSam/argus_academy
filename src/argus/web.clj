(ns argus.web
  (:require [argus.store :as store]
            [clojure.data.json :as json]
            [clojure.java.io :as io])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.io RandomAccessFile]
           [java.net InetAddress InetSocketAddress]
           [java.nio.charset StandardCharsets]
           [java.util UUID]
           [java.util.concurrent Executors]))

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
   "/app.js" ["app.js" "text/javascript; charset=utf-8"]
   "/style.css" ["style.css" "text/css; charset=utf-8"]})

(defn post-body [^HttpExchange exchange]
  (let [data (.readNBytes (.getRequestBody exchange) 65537)]
    (when (> (alength data) 65536)
      (throw (ex-info "Request is too large." {})))
    (json/read-str (String. data StandardCharsets/UTF_8) :key-fn keyword)))

(defn public-match [row]
  (-> row
      (assoc :playable (boolean (:playback row)) :retryable (boolean (:source row)))
      (dissoc :capture_directory :source :playback)))

(defn post! [{:keys [db command]} exchange uri]
  (case uri
    "/api/import"
    (let [input (:path (post-body exchange))
          file (when (string? input) (io/file input))]
      (if (and file (.isAbsolute file) (.isFile file))
        (json! exchange 202 {:id (store/create! db "queued" (.getCanonicalPath file) nil)})
        (json! exchange 400 {:error "Enter the absolute path to a readable local video."})))

    "/api/retry"
    (let [id (:id (post-body exchange))]
      (if (and (string? id) (store/retry! db id))
        (json! exchange 202 {:id id})
        (json! exchange 409 {:error "This match cannot be queued for analysis."})))

    ("/api/start" "/api/stop")
    (if (compare-and-set! command nil (if (= uri "/api/start") :start :stop))
      (json! exchange 202 {:queued true})
      (json! exchange 409 {:error "A capture command is already queued."}))

    (json! exchange 404 {:error "Page not found."})))

(defn route! [{:keys [db status token port config-path] :as app} ^HttpExchange exchange]
  (let [uri (.getPath (.getRequestURI exchange))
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
                           :matches (mapv public-match (store/matches db))})

      (re-matches #"/video/[0-9a-f-]{36}" uri)
      (serve-video! exchange (:playback (store/match-by-id db (subs uri 7))))

      (contains? assets uri)
      (let [[resource mime] (assets uri)]
        (with-open [in (io/input-stream (io/resource (str "public/" resource)))]
          (send-bytes! exchange 200 mime (.readAllBytes in))))

      :else (json! exchange 404 {:error "Page not found."}))))

(defn start-server! [app port]
  (let [server (HttpServer/create (InetSocketAddress. (InetAddress/getByName "127.0.0.1") port) 32)
        executor (Executors/newVirtualThreadPerTaskExecutor)
        app (assoc app :port (.getPort (.getAddress server)) :token (str (UUID/randomUUID)))]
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
