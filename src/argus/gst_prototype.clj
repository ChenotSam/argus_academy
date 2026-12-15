(ns argus.gst-prototype
  (:gen-class)
  (:require [argus.gst-windows :as windows]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [com.sun.jna NativeLibrary]
           [com.sun.jna.ptr PointerByReference]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]
           [java.util.concurrent TimeUnit]
           [org.freedesktop.gstreamer Bus$EOS Bus$ERROR ElementFactory Gst Pipeline State StateChangeReturn]
           [org.freedesktop.gstreamer.event EOSEvent]))

(defn- call-native [^NativeLibrary library name result-type & args]
  (.invoke (.getFunction library name) result-type (to-array args)))

(defn- save-restore-token! [file token]
  (let [path (.toPath (io/file file))
        permissions (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]
    (when-not (Files/exists path (make-array java.nio.file.LinkOption 0))
      (Files/createFile path (into-array FileAttribute [permissions])))
    (spit file (or token ""))))

(defn- with-portal [record!]
  (let [helper (or (System/getenv "ARGUS_GST_PORTAL_LIBRARY") "target/libargus-gst-portal.so")
        restore-file (System/getenv "ARGUS_GST_RESTORE_FILE")
        token (when restore-file
                (if (.isFile (io/file restore-file)) (str/trim (slurp restore-file)) ""))
        error (PointerByReference.)]
    (when-not (.isFile (io/file helper))
      (throw (ex-info "Build the Wayland portal helper first. See GStreamer prototype in the README." {})))
    (with-open [portal (NativeLibrary/getInstance (.getAbsolutePath (io/file helper)))]
      (let [capture (call-native portal "argus_portal_open" com.sun.jna.Pointer token error)]
        (when-not capture
          (let [failure (.getValue error)
                message (if failure
                          (try (call-native portal "argus_portal_error" String failure)
                               (finally (call-native portal "argus_portal_free_error" Void/TYPE failure)))
                          "The Wayland capture portal did not return a stream.")]
            (throw (ex-info message {}))))
        (try
          (when restore-file
            (save-restore-token! restore-file (call-native portal "argus_portal_token" String capture)))
          (record! {:fd (call-native portal "argus_portal_fd" Integer/TYPE capture)
                    :node (Integer/toUnsignedString (call-native portal "argus_portal_node" Integer/TYPE capture))})
          (finally (call-native portal "argus_portal_close" Void/TYPE capture)))))))

(def resolutions {"720p" [1280 720 4500] "1080p" [1920 1080 8000]})

(defn- pipeline-description [{:keys [mode audio? resolution]} encoder]
  (let [[width height bitrate] (resolutions resolution)
        video-source (case mode
                       "test" "videotestsrc is-live=true pattern=ball"
                       "wayland" "pipewiresrc name=source do-timestamp=true"
                       "windows" "d3d11screencapturesrc name=source capture-api=wgc window-capture-mode=client show-cursor=false")
        audio-source (case mode
                       "test" "audiotestsrc is-live=true"
                       "wayland" "pulsesrc name=audio"
                       "windows" "wasapi2src name=audio loopback-mode=include-process-tree")
        hardware? (= encoder "mfh264enc")
        tuning (if hardware? "" " speed-preset=veryfast tune=zerolatency key-int-max=60")]
    (str "mp4mux name=mux faststart=true ! filesink name=output "
         video-source " ! queue ! videoconvert ! videoscale add-borders=true ! videorate "
         "! video/x-raw,format=" (if hardware? "NV12" "I420")
         ",width=" width ",height=" height ",framerate=30/1,pixel-aspect-ratio=1/1 "
         "! " encoder " bitrate=" bitrate tuning " ! h264parse ! queue ! mux.video_0 "
         (when audio?
           (str audio-source " ! queue ! audioconvert ! audioresample "
                "! audio/x-raw,rate=48000,channels=2 ! voaacenc bitrate=128000 ! aacparse ! queue ! mux.audio_0")))))

(defn- configure-source! [^Pipeline pipeline {:keys [mode audio? monitor]} source]
  (case mode
    "wayland" (let [video (.getElementByName pipeline "source")]
                (.set video "fd" (:fd source))
                (.set video "path" (:node source))
                (when monitor (.set (.getElementByName pipeline "audio") "device" monitor)))
    "windows" (do
                (.set (.getElementByName pipeline "source") "window-handle" (:hwnd source))
                (when audio?
                  (.set (.getElementByName pipeline "audio") "loopback-target-pid" (:pid source))))
    "test" nil))

(defn- record! [{:keys [seconds mode software? resolution] :as options} destination source]
  (let [encoder (if (and (= mode "windows") (not software?) (ElementFactory/find "mfh264enc"))
                  "mfh264enc"
                  "x264enc")
        ^Pipeline pipeline (Gst/parseLaunch (pipeline-description options encoder))
        bus (.getBus pipeline)
        finished (promise)
        eos (reify Bus$EOS (endOfStream [_ _] (deliver finished :eos)))
        error (reify Bus$ERROR
                (errorMessage [_ _ _ message] (deliver finished (ex-info message {}))))]
    (try
      (.set (.getElementByName pipeline "output") "location" (str destination))
      (configure-source! pipeline options source)
      (.connect bus ^Bus$EOS eos)
      (.connect bus ^Bus$ERROR error)
      (when (or (= StateChangeReturn/FAILURE (.play pipeline))
                (not= State/PLAYING (.getState pipeline 15 TimeUnit/SECONDS)))
        (throw (or (when (realized? finished) (let [value @finished] (when (instance? Throwable value) value)))
                   (ex-info "GStreamer could not start the recording within 15 seconds." {}))))
      (println (str "Recording " resolution " at 30 fps for " seconds " seconds using " encoder "…"))
      (when (= :recording (deref finished (* 1000 seconds) :recording))
        (.sendEvent pipeline (EOSEvent.)))
      (let [result (deref finished 15000 :timeout)]
        (cond
          (instance? Throwable result) (throw result)
          (= :timeout result) (throw (ex-info "GStreamer did not finalize the MP4." {}))))
      (finally
        (.setState pipeline State/NULL)
        (.disconnect bus ^Bus$EOS eos)
        (.disconnect bus ^Bus$ERROR error)
        (.dispose pipeline)))))

(def usage
  (str "Usage: clojure -M:record-prototype test|wayland|windows OUTPUT.mp4 SECONDS "
       "[PULSE_MONITOR] [--resolution 720p|1080p] [--no-audio] [--software]"))

(defn- parse-options [[mode output duration & options]]
  (let [seconds (some-> duration parse-long)
        valid-mode? (#{"test" "wayland" "windows"} mode)]
    (when-not (and valid-mode? output (str/ends-with? (str/lower-case output) ".mp4")
                   seconds (<= 1 seconds 300))
      (throw (ex-info usage {})))
    (let [options (loop [[option & remaining] options
                         parsed {:mode mode :seconds seconds :target (.getAbsoluteFile (io/file output))
                                 :resolution (if (= mode "windows") "1080p" "720p")}]
                    (cond
                      (nil? option) parsed
                      (and (= option "--resolution") (contains? resolutions (first remaining)))
                      (recur (next remaining) (assoc parsed :resolution (first remaining)))
                      (and (= mode "windows") (= option "--no-audio"))
                      (recur remaining (assoc parsed :no-audio? true))
                      (and (= mode "windows") (= option "--software"))
                      (recur remaining (assoc parsed :software? true))
                      (and (= mode "wayland") (not (:monitor parsed)) (not (str/starts-with? option "--")))
                      (recur remaining (assoc parsed :monitor option))
                      :else (throw (ex-info usage {}))))]
      (assoc options :audio? (or (= mode "test") (boolean (:monitor options))
                                 (and (= mode "windows") (not (:no-audio? options))))))))

(defn -main [& args]
  (try
    (let [{:keys [mode target] :as options} (parse-options args)]
      (when (and (= mode "windows") (not (str/starts-with? (System/getProperty "os.name") "Windows")))
        (throw (ex-info "The windows capture mode requires Windows. Use test or wayland on this computer." {})))
      (when (.exists target)
        (throw (ex-info "Choose a new output file. The prototype does not overwrite recordings." {})))
      (Gst/init)
      (try
        (let [temp (Files/createTempFile (.toPath (.getParentFile target)) "argus-capture-" ".part"
                                         (make-array FileAttribute 0))]
          (try
            (let [capture #(record! options temp %)]
              (case mode
                "test" (capture nil)
                "wayland" (with-portal capture)
                "windows" (capture (windows/game-window))))
            (when (zero? (Files/size temp))
              (throw (ex-info "The capture ended without writing any data." {})))
            (Files/move temp (.toPath target) (make-array java.nio.file.CopyOption 0))
            (println "Saved" (.getPath target))
            (finally (Files/deleteIfExists temp))))
        (finally (Gst/deinit))))
    (catch Exception e
      (binding [*out* *err*] (println (.getMessage e)))
      (System/exit 1))
    (catch UnsatisfiedLinkError e
      (binding [*out* *err*] (println "Could not load the native GStreamer libraries." (.getMessage e)))
      (System/exit 1))))
