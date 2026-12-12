(ns argus.store
  (:require [clojure.data.json :as json])
  (:import [java.sql DriverManager PreparedStatement]
           [java.time Instant]
           [java.util UUID]))

(defn connection [db]
  (let [conn (DriverManager/getConnection (str "jdbc:sqlite:" db))]
    (with-open [stmt (.createStatement conn)]
      (.execute stmt "PRAGMA busy_timeout = 5000"))
    conn))

(defn bind! [^PreparedStatement statement params]
  (doseq [[index value] (map-indexed vector params)]
    (.setObject statement (inc index) value))
  statement)

(defn execute! [conn sql & params]
  (with-open [stmt (bind! (.prepareStatement conn sql) params)]
    (.executeUpdate stmt)))

(defn query [conn sql & params]
  (with-open [stmt (bind! (.prepareStatement conn sql) params)
              rs (.executeQuery stmt)]
    (let [metadata (.getMetaData rs)
          columns (range 1 (inc (.getColumnCount metadata)))]
      (loop [rows []]
        (if (.next rs)
          (recur (conj rows (into {} (map (fn [column]
                                            [(keyword (.getColumnLabel metadata column))
                                             (.getObject rs (int column))])
                                          columns))))
          rows)))))

(defn initialize! [db]
  (with-open [conn (connection db)]
    (execute! conn "CREATE TABLE IF NOT EXISTS matches (
      id TEXT PRIMARY KEY, created TEXT NOT NULL, state TEXT NOT NULL,
      source TEXT, playback TEXT, duration_ms INTEGER, detector TEXT,
      markers TEXT, error TEXT, capture_directory TEXT, partial INTEGER DEFAULT 0)")
    (execute! conn "UPDATE matches SET state='error', error='Analysis interrupted. Retry from the saved recording.' WHERE state='processing'")))

(defn create! [db state source capture-directory]
  (let [id (str (UUID/randomUUID))]
    (with-open [conn (connection db)]
      (execute! conn "INSERT INTO matches (id, created, state, source, capture_directory)
                      VALUES (?, ?, ?, ?, ?)"
                id (str (Instant/now)) state source capture-directory))
    id))

(defn matches [db]
  (with-open [conn (connection db)]
    (mapv #(update % :markers (fn [value] (if value (json/read-str value :key-fn keyword) [])))
          (query conn "SELECT * FROM matches ORDER BY created DESC"))))

(defn match-by-id [db id]
  (with-open [conn (connection db)]
    (first (query conn "SELECT * FROM matches WHERE id=?" id))))

(defn capture-rows [db]
  (with-open [conn (connection db)]
    (query conn "SELECT * FROM matches WHERE state IN ('starting', 'recording', 'stopping')")))

(defn state! [db id state error]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET state=?, error=? WHERE id=?" state error id)))

(defn attach! [db id source partial?]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET source=?, partial=?, state='queued', error=NULL WHERE id=?"
              source (if partial? 1 0) id)))

(defn finish! [db id playback duration version markers]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET playback=?, duration_ms=?, detector=?, markers=?, state='ready', error=NULL WHERE id=?"
              playback duration version (json/write-str markers) id)))

(defn save-playback! [db id playback duration]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET playback=?, duration_ms=? WHERE id=?" playback duration id)))

(defn retry! [db id]
  (with-open [conn (connection db)]
    (pos? (execute! conn "UPDATE matches SET state='queued', error=NULL
                          WHERE id=? AND source IS NOT NULL AND state IN ('ready', 'error')" id))))
