(ns argus.frontend
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

(defn compile! []
  (let [options (edn/read-string (slurp "cljs.edn"))
        output (io/file (:output-to options))
        inputs (concat (map io/file ["cljs.edn" "dev/deps.edn" "dev/argus/frontend.clj"])
                       (mapcat #(file-seq (io/file %)) ["frontend" "shared"]))]
    (when (or (not (.isFile output))
              (not (.isDirectory (io/file (:output-dir options))))
              (some #(> (.lastModified %) (.lastModified output)) inputs))
      (println "Compiling the Argus browser client…")
      ((requiring-resolve 'cljs.build.api/build)
       ((requiring-resolve 'cljs.build.api/inputs) "frontend" "shared") options))))

(defn -main [& [entry & args]]
  (compile!)
  (if entry
    (apply (requiring-resolve (symbol entry "-main")) args)
    (shutdown-agents)))
