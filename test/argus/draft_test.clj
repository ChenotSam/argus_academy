(ns argus.draft-test
  (:require [argus.draft-rules :as draft]
            [argus.roster :as roster]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]])
  (:import [javax.imageio ImageIO]))

(deftest conquest-order
  (is (= "OCOCOCOCCOOCCOOC" (apply str (map (comp first :side) draft/turns))))
  (is (= (concat (repeat 6 "Ban") (repeat 10 "Pick")) (map :action draft/turns)))
  (is (= draft/initial (draft/choose draft/initial "  ")))
  (let [start (draft/choose draft/initial "Jing Wei")
        full (reduce draft/choose start (map #(str "God " %) (range 1 16)))]
    (is (= start (draft/choose start "jÍng-wei")))
    (is (= 16 (count (:history full))))
    (is (= full (draft/choose full "Extra")))
    (is (= full (draft/choose (draft/undo full) "God 15")))))

(deftest portrait-order
  (let [sheet (ImageIO/read (io/resource "public/gods.png"))]
    (is (= (.getWidth sheet) (.getHeight sheet)))
    (is (zero? (mod (.getWidth sheet) 10))))
  (is (= 98 (count roster/gods) (count draft/portraits)))
  (doseq [[i [title]] (map-indexed vector roster/gods)]
    (is (= i (draft/portraits (draft/name-key title))) title)))

(deftest fearless-series
  (let [groups (nth (iterate draft/add-group draft/initial) 12)
        filled (reduce draft/choose groups (map #(str "Prior " %) (range 120)))
        editing (assoc filled :editing 11)
        full (reduce draft/choose filled (map #(str "Current " %) (range 16)))
        after (draft/next-game full)]
    (is (= 0 (:editing groups)))
    (is (nil? (:editing filled)))
    (is (= (repeat 12 10) (map count (:games filled))))
    (is (= editing (draft/choose editing "Overflow")))
    (is (= filled (draft/choose filled "Prior 0")))
    (is (= filled (draft/next-game filled)))
    (is (empty? (:history after)))
    (is (= 6 (count (peek (:games after)))))
    (is (= after (draft/choose after "Prior 119")))
    (is (= after (draft/choose after "Current 5")))
    (let [picked (assoc (draft/choose after "Current 6") :editing 12)]
      (is (= ["Current 6"] (:history picked)))
      (is (= picked (draft/choose picked "Current 6"))))))

(deftest fearless-queue
  (let [full (vec (range 10)) games [[] full [] ["Agni"]]]
    (is (= [2 3 0] (map #(draft/next-group games %) [0 2 3])))
    (is (nil? (draft/next-group [full full] 1)))))
