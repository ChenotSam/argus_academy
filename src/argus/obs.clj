(ns argus.obs
  (:require [clojure.data.json :as json])
  (:import [java.net URI]
           [java.net.http HttpClient WebSocket WebSocket$Listener]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.time Duration]
           [java.util Base64 UUID]
           [java.util.concurrent LinkedBlockingQueue TimeUnit]))

(defn sha64 [value]
  (.encodeToString (Base64/getEncoder)
                   (.digest (MessageDigest/getInstance "SHA-256")
                            (.getBytes ^String value StandardCharsets/UTF_8))))

(defn authentication [password {:keys [salt challenge]}]
  (sha64 (str (sha64 (str password salt)) challenge)))

(defn receive! [{:keys [queue]}]
  (let [result (.poll ^LinkedBlockingQueue queue 4 TimeUnit/SECONDS)]
    (cond
      (nil? result) (throw (ex-info "OBS did not respond. Check the WebSocket connection." {}))
      (instance? Throwable result) (throw result)
      :else result)))

(defn send! [{:keys [socket]} message]
  (.get (.sendText ^WebSocket socket (json/write-str message) true) 4 TimeUnit/SECONDS))

(defn close! [{:keys [socket]}]
  (when socket (.abort ^WebSocket socket)))

(defn connect! [{:keys [port password]}]
  (let [queue (LinkedBlockingQueue.)
        buffer (StringBuilder.)
        listener (reify WebSocket$Listener
                   (onOpen [_ ws] (.request ws 1))
                   (onText [_ ws data last?]
                     (.append buffer ^CharSequence data)
                     (when last?
                       (try (.add queue (json/read-str (str buffer) :key-fn keyword))
                            (catch Exception e (.add queue e)))
                       (.setLength buffer 0))
                     (.request ws 1)
                     nil)
                   (onClose [_ _ code _]
                     (.add queue (ex-info (str "OBS WebSocket closed (" code "). Check credentials and OBS.") {}))
                     nil)
                   (onError [_ _ error] (.add queue error)))
        socket (-> (HttpClient/newHttpClient) .newWebSocketBuilder
                   (.connectTimeout (Duration/ofSeconds 3))
                   (.buildAsync (URI/create (str "ws://127.0.0.1:" port)) listener)
                   (.get 4 TimeUnit/SECONDS))
        connection {:socket socket :queue queue}]
    (try
      (let [{:keys [op d]} (receive! connection)]
        (when-not (and (= 0 op) (:authentication d) (seq password))
          (throw (ex-info "Enable password authentication in OBS WebSocket settings." {})))
        (send! connection {:op 1 :d {:rpcVersion 1 :eventSubscriptions 0
                                     :authentication (authentication password (:authentication d))}})
        (when-not (= 2 (:op (receive! connection)))
          (throw (ex-info "OBS rejected the WebSocket handshake." {})))
        connection)
      (catch Exception e
        (close! connection)
        (throw e)))))

(defn request!
  ([connection name] (request! connection name {}))
  ([connection name data]
   (let [id (str (UUID/randomUUID))]
     (send! connection {:op 6 :d {:requestType name :requestId id :requestData data}})
     (loop []
       (let [{:keys [op d]} (receive! connection)]
         (if (and (= 7 op) (= id (:requestId d)))
           (if (get-in d [:requestStatus :result])
             (:responseData d)
             (throw (ex-info (str "OBS " name " failed. " (get-in d [:requestStatus :comment]))
                             {:request name :rejected true})))
           (recur)))))))
