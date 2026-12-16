(ns argus.store
  (:require [clojure.data.json :as json])
  (:import [java.sql DriverManager PreparedStatement]
           [java.time Instant]
           [java.util UUID]))

(defn connection [db]
  (let [conn (DriverManager/getConnection (str "jdbc:sqlite:" db))]
    (with-open [stmt (.createStatement conn)]
      (.execute stmt "PRAGMA foreign_keys = ON")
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
    (execute! conn "CREATE TABLE IF NOT EXISTS review_notes (
      note_id INTEGER PRIMARY KEY AUTOINCREMENT,
      match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
      role TEXT NOT NULL, offset_ms INTEGER NOT NULL, body TEXT NOT NULL)")
    (when-not (some #(= "clock_offset_ms" (:name %)) (query conn "PRAGMA table_info(matches)"))
      (execute! conn "ALTER TABLE matches ADD COLUMN clock_offset_ms INTEGER"))
    ;; Keep the last successful timeline intact until its replacement commits.
    (when-not (some #(= "preview" (:name %)) (query conn "PRAGMA table_info(matches)"))
      (execute! conn "ALTER TABLE matches ADD COLUMN preview TEXT"))
    (when-not (some #(= "capture_end" (:name %)) (query conn "PRAGMA table_info(matches)"))
      (execute! conn "ALTER TABLE matches ADD COLUMN capture_end TEXT"))
    (when-not (some #(= "title" (:name %)) (query conn "PRAGMA table_info(matches)"))
      (execute! conn "ALTER TABLE matches ADD COLUMN title TEXT"))
    (execute! conn "CREATE TABLE IF NOT EXISTS frame_decisions (
      video_sha256 TEXT NOT NULL, detector_sha256 TEXT NOT NULL, offset_ms INTEGER NOT NULL,
      model TEXT NOT NULL, prompt_version TEXT NOT NULL, response_json TEXT NOT NULL,
      created TEXT NOT NULL, PRIMARY KEY(video_sha256, detector_sha256, offset_ms))")
    (execute! conn "CREATE TABLE IF NOT EXISTS completed_scans (
      video_sha256 TEXT NOT NULL, detector_sha256 TEXT NOT NULL, fps INTEGER NOT NULL,
      offsets_json TEXT NOT NULL, PRIMARY KEY(video_sha256, detector_sha256, fps))")
    (execute! conn "UPDATE matches SET state='error', error='Analysis interrupted.' WHERE state='processing'")))

(defn create! [db state source capture-directory & [title]]
  (let [id (str (UUID/randomUUID))]
    (with-open [conn (connection db)]
      (execute! conn "INSERT INTO matches (id, created, state, source, capture_directory, title)
                      VALUES (?, ?, ?, ?, ?, ?)"
                id (str (Instant/now)) state source capture-directory title))
    id))

(defn set-clock! [db id offset]
  (with-open [conn (connection db)]
    (pos? (execute! conn "UPDATE matches SET clock_offset_ms=? WHERE id=?" offset id))))

(defn save-note! [db {:keys [id note_id role offset_ms body]}]
  (with-open [conn (connection db)]
    (pos? (if note_id
            (execute! conn "UPDATE review_notes SET body=?, offset_ms=?
                            WHERE note_id=? AND match_id=? AND role=?
                            AND ? BETWEEN 0 AND (SELECT duration_ms FROM matches WHERE id=?)"
                      body offset_ms note_id id role offset_ms id)
            (execute! conn "INSERT INTO review_notes (match_id, role, offset_ms, body)
                            SELECT id, ?, ?, ? FROM matches WHERE id=? AND ? BETWEEN 0 AND duration_ms"
                      role offset_ms body id offset_ms)))))

(defn delete-note! [db id note-id]
  (with-open [conn (connection db)]
    (pos? (execute! conn "DELETE FROM review_notes WHERE match_id=? AND note_id=?" id note-id))))

(defn matches [db]
  (with-open [conn (connection db)]
    (let [notes (group-by :match_id (query conn "SELECT * FROM review_notes ORDER BY offset_ms, note_id"))]
      (mapv (fn [row]
              (-> row
                (assoc :notes (get notes (:id row) []))
                (update :markers #(if % (json/read-str % :key-fn keyword) []))
                (update :preview #(when % (json/read-str % :key-fn keyword)))))
            (query conn "SELECT * FROM matches ORDER BY created DESC")))))

(defn match-by-id [db id]
  (with-open [conn (connection db)]
    (first (query conn "SELECT * FROM matches WHERE id=?" id))))

(defn capture-end [row]
  (when-let [value (:capture_end row)] (json/read-str value :key-fn keyword)))

(defn schedule-end! [db id ending]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET capture_end=? WHERE id=? AND capture_end IS NULL
                    AND state IN ('starting','recording')" (json/write-str ending) id)))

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

(defn save-preview! [db id detector markers]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET preview=? WHERE id=? AND state='processing'"
              (json/write-str {:detector detector :markers markers}) id)))

(defn finish! [db id playback duration version markers]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET playback=?, duration_ms=?, detector=?, markers=?, preview=NULL, state='ready', error=NULL WHERE id=?"
              playback duration version (json/write-str markers) id)))

(defn save-playback! [db id playback duration]
  (with-open [conn (connection db)]
    (execute! conn "UPDATE matches SET playback=?, duration_ms=? WHERE id=?" playback duration id)))

(defn retry! [db id]
  (with-open [conn (connection db)]
    (pos? (execute! conn "UPDATE matches SET state='queued', error=NULL
                          WHERE id=? AND source IS NOT NULL AND state IN ('ready', 'error')" id))))

(defn remove-match! [db id]
  (with-open [conn (connection db)]
    (pos? (execute! conn "DELETE FROM matches WHERE id=? AND state IN ('ready', 'error')" id))))
