#!/bin/sh
set -eu

launcher=/opt/argus-academy/bin/ArgusAcademy
if [ ! -x "$launcher" ]; then
  echo "Install the Argus Academy .deb before enabling autostart." >&2
  exit 1
fi

directory=${XDG_CONFIG_HOME:-"$HOME/.config"}/autostart
mkdir -p "$directory"
cat > "$directory/argus-academy.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Argus Academy
Exec=$launcher --background
Terminal=false
DESKTOP
"$launcher"
