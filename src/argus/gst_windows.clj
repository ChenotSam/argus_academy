(ns argus.gst-windows
  (:require [clojure.string :as str])
  (:import [com.sun.jna Pointer]
           [com.sun.jna.platform.win32 User32 WinDef$HWND WinDef$RECT WinUser
            WinUser$WINDOWPLACEMENT WinUser$WNDENUMPROC]
           [com.sun.jna.ptr IntByReference]
           [java.lang ProcessHandle]))

(defn smite-process? [command]
  (some-> command
          (str/split #"[/\\]")
          peek
          str/lower-case
          (#{"smite.exe" "smite2.exe" "smite-win64-shipping.exe" "smite2-win64-shipping.exe"
              "hemingway-win64-shipping.exe"})
          boolean))

(defn- game-pids []
  (with-open [processes (ProcessHandle/allProcesses)]
    (into #{}
          (keep (fn [^ProcessHandle process]
                  (when (smite-process? (.orElse (.command (.info process)) nil))
                    (.pid process))))
          (iterator-seq (.iterator processes)))))

(defn- visible-window-area [^User32 user32 ^WinDef$HWND window]
  (let [placement (WinUser$WINDOWPLACEMENT.)
        bounds (WinDef$RECT.)]
    (when (and (.IsWindowVisible user32 window)
               (.booleanValue (.GetWindowPlacement user32 window placement))
               (not= WinUser/SW_SHOWMINIMIZED (.showCmd placement))
               (.GetClientRect user32 window bounds))
      (* (- (.right bounds) (.left bounds))
         (- (.bottom bounds) (.top bounds))))))

(defn game-window []
  (let [pids (game-pids)
        user32 User32/INSTANCE
        best (volatile! nil)]
    (when (empty? pids)
      (throw (ex-info "Open SMITE 2 before starting Windows capture." {})))
    (let [find-window (reify WinUser$WNDENUMPROC
                        (callback [_ window _]
                          (let [pid-ref (IntByReference.)]
                            (.GetWindowThreadProcessId user32 window pid-ref)
                            (let [pid (Integer/toUnsignedLong (.getValue pid-ref))]
                              (when (contains? pids pid)
                                (when-let [area (visible-window-area user32 window)]
                                  (when (> area (:area @best 0))
                                    (vreset! best {:pid pid :area area
                                                   :hwnd (Pointer/nativeValue (.getPointer window))}))))))
                          true))]
      (when-not (.EnumWindows user32 find-window nil)
        (throw (ex-info "Windows could not enumerate game windows." {}))))
    (or @best (throw (ex-info "No visible SMITE 2 window found. Restore the game window and try again." {})))))
