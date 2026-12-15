{ pkgs ? import <nixpkgs> {} }:

let
  inherit (pkgs) lib gst_all_1;
  plugins = with gst_all_1; [
    gstreamer
    gst-plugins-base
    gst-plugins-good
    gst-plugins-bad
    gst-plugins-ugly
    pkgs.pipewire
  ];
in
pkgs.mkShell {
  packages = plugins ++ (with pkgs; [ clojure glib pkg-config pulseaudio ffmpeg ]);
  LD_LIBRARY_PATH = lib.makeLibraryPath [ gst_all_1.gstreamer pkgs.glib ];
  GST_PLUGIN_SYSTEM_PATH_1_0 = lib.makeSearchPath "lib/gstreamer-1.0" plugins;
}
