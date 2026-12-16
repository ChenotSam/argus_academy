(ns argus.time)

(defn- pad [n width]
  (let [s (str n)]
    (str (apply str (repeat (- width (count s)) "0")) s)))

(defn timestamp [ms]
  (let [seconds (quot ms 1000)
        hours (quot seconds 3600)]
    (str (when (pos? hours) (str hours ":"))
         (pad (mod (quot seconds 60) 60) 2) ":" (pad (mod seconds 60) 2))))

(defn frame-time [ms]
  (str (timestamp ms) "." (pad (mod (long ms) 1000) 3)))

(defn note-time [ms offset]
  (if (nil? offset)
    (frame-time ms)
    (let [game (+ ms offset)
          seconds (quot (abs game) 1000)]
      (str (when (neg? game) "−") (quot seconds 60) ":" (pad (mod seconds 60) 2)))))

(defn clock-offset [value playhead]
  (when-let [[_ sign minutes seconds] (re-matches #"(-?)([0-9]{1,5}):([0-5][0-9])" value)]
    (- (* (if (= "-" sign) -1000 1000)
          (+ (* 60 (parse-long minutes)) (parse-long seconds)))
       playhead)))
