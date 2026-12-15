(ns argus.verifier-test
  (:require [argus.verifier :as v]
            [argus.media :as media]
            [clojure.data.json :as json]
            [clojure.java.io :as io]
            [argus.decision :as decision]
            [clojure.test :refer [deftest is]]))

(def manifest {:recording-id "73mFosXaaEs"
               :frames [{:id "03" :video-time-ms 162000}
                        {:id "04" :video-time-ms 162500}]})

(defn simulate [verdict events]
  (v/result manifest
            (json/write-str {:usage {:cost 0.001}
                             :choices [{:message {:content (json/write-str
                                                            {:verdict verdict :events events})}}]})))

(deftest fixtures
  (let [positive (v/result manifest (slurp "test/fixtures/first-blood.json"))
        negative (v/result manifest (slurp "test/fixtures/combat.json"))]
    (is (= [[162000 true :elimination]]
           (mapv (juxt :video-time-ms :first-blood? :event-type) (:events positive))))
    (is (= :rejected (:verdict negative)))
    (is (empty? (:events negative)))
    (is (= :uncertain (:verdict (simulate "uncertain" []))))))

(deftest timeline
  (let [a {:event_type "elimination" :evidence_frame_id "03" :killer nil
           :victim "A" :first_blood true :local_death nil}
        repeat-a (assoc a :evidence_frame_id "04")
        b (assoc repeat-a :victim "B" :first_blood nil)
        result (simulate "confirmed" [b a repeat-a])]
    (is (= ["A" "B"] (mapv :victim (:events result))))
    (is (not (contains? (second (:events result)) :first-blood?)))
    (is (= 0.001 (get-in result [:usage :cost])))
    (doseq [[verdict events] [["confirmed" []] ["uncertain" [a]] ["other" []]
                              ["confirmed" [(assoc a :evidence_frame_id "99")]]
                              ["confirmed" [(assoc a :first_blood "yes")]]
                              ["confirmed" [(assoc a :event_type "tower")]]]]
      (is (thrown? clojure.lang.ExceptionInfo (simulate verdict events))))))

(deftest request-and-cache
  (let [dir (.toFile (java.nio.file.Files/createTempDirectory "window" (make-array java.nio.file.attribute.FileAttribute 0)))]
    (try
      (javax.imageio.ImageIO/write (java.awt.image.BufferedImage. 20 20 1) "jpg" (io/file dir "01.jpg"))
      (with-redefs [decision/submit!
                    (fn [_ questions]
                      {:answers (into {} (for [k (keys questions)]
                                           [k {:type "noul" :noul (if (= :first_blood k) 0.99 0.01)}]))})]
        (let [frames [{:id "01" :file "01.jpg" :video-time-ms 123}]
              raw (v/verify! dir frames)
              result (v/result {:recording-id "test" :frames frames} raw)]
          (is (= raw (slurp (io/file dir "response.json"))))
          (is (= 123 (get-in result [:events 0 :video-time-ms])))
          (is (true? (get-in result [:events 0 :first-blood?])))))
      (finally (doseq [file (reverse (file-seq dir))] (.delete file))))))

(deftest pause-aware-replay
  (let [response (fn [paused]
                   {:answers (into {} (for [k (keys decision/events)]
                                        [k {:type "noul" :noul (case k :paused paused :tower 0.99 0.01)}]))})
        raw (json/write-str {:detector-version decision/version
                             :decisions [(response 0.99) (response 0.01) (response 0.01)]})
        frames (mapv (fn [ms] {:id (str ms) :video-time-ms ms}) [0 500 1000])]
    (is (= [500] (mapv :video-time-ms (:events (v/result {:frames frames} raw)))))))

(deftest variable-frame-rate
  (when (= "1" (System/getenv "ARGUS_TEST_MEDIA"))
    (let [dir (.toFile (java.nio.file.Files/createTempDirectory "pts" (make-array java.nio.file.attribute.FileAttribute 0)))
          video (io/file dir "sample.mkv")]
      (try
        (media/run-command!
         [(v/ffmpeg-path) "-loglevel" "error" "-f" "lavfi" "-i" "testsrc2=size=320x180:rate=10:duration=3"
          "-vf" "select='eq(n,0)+eq(n,7)+eq(n,9)+eq(n,13)+eq(n,21)'"
          "-fps_mode" "vfr" "-c:v" "ffv1" video] 15)
        (is (= [700 1300 2100] (mapv :video-time-ms (v/extract! video 600 3 dir))))
        (finally (doseq [file (reverse (file-seq dir))] (.delete file)))))))
