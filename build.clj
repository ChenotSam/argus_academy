(ns build
  (:require [clojure.tools.build.api :as b]))

(def version "0.1.0")
(def class-dir "target/classes")
(def basis (delay (b/create-basis {:project "deps.edn"})))

(defn uber [_]
  (b/delete {:path "target"})
  (b/copy-dir {:src-dirs ["src" "resources"] :target-dir class-dir})
  (b/compile-clj {:basis @basis :src-dirs ["src"] :class-dir class-dir :ns-compile '[argus.main]})
  (b/uber {:class-dir class-dir :uber-file "target/input/argus-academy.jar"
           :basis @basis :main 'argus.main}))

(defn package [_]
  (uber nil)
  (b/copy-dir {:src-dirs ["packaging"] :target-dir "target/input/setup"})
  (let [windows? (.startsWith (System/getProperty "os.name") "Windows")
        result (b/process {:command-args (into ["jpackage" "--name" "ArgusAcademy"
                                               "--type" (if windows? "msi" "deb")
                                               "--input" "target/input" "--dest" "target/installers"
                                               "--main-jar" "argus-academy.jar" "--main-class" "argus.main"
                                               "--app-version" version "--java-options" "--enable-native-access=ALL-UNNAMED"
                                               "--add-modules"
                                               "java.desktop,java.net.http,java.sql,jdk.httpserver"
                                               "--vendor" "Argus Academy"]
                                              (if windows?
                                                ["--win-per-user-install" "--win-menu" "--win-shortcut"]
                                                ["--linux-package-name" "argus-academy" "--linux-shortcut"
                                                 "--linux-package-deps" "ffmpeg, tesseract-ocr, tesseract-ocr-eng, obs-studio"]))})]
    (when-not (zero? (:exit result))
      (throw (ex-info "jpackage failed." result)))))
