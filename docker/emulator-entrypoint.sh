#!/usr/bin/env bash
set -euo pipefail

if [ ! -r /dev/kvm ] || [ ! -w /dev/kvm ]; then
    echo "ERROR: /dev/kvm is not readable/writable inside container. Ensure KVM is enabled on the host." >&2
    exit 1
fi

SYS_IMG="$(cat /opt/android-sdk/selected-system-image.txt)"
AVD_NAME="${AVD_NAME:-pixel_test}"
mkdir -p "${ANDROID_AVD_HOME}" "${HOME}/.android"

if [ ! -d "${ANDROID_AVD_HOME}/${AVD_NAME}.avd" ]; then
    DEVICE_ID="pixel"
    if avdmanager list device -c | grep -Fxq "pixel_8"; then
        DEVICE_ID="pixel_8"
    fi
    echo "Creating AVD '${AVD_NAME}' (${SYS_IMG}, device=${DEVICE_ID})..."
    echo "no" | avdmanager create avd \
        -n "${AVD_NAME}" \
        -k "${SYS_IMG}" \
        --device "${DEVICE_ID}" \
        --force

    CFG="${ANDROID_AVD_HOME}/${AVD_NAME}.avd/config.ini"
    if [ -f "${CFG}" ]; then
        if grep -q '^hw\.keyboard=' "${CFG}"; then
            sed -i 's/^hw\.keyboard=.*/hw.keyboard=yes/' "${CFG}"
        else
            echo "hw.keyboard=yes" >> "${CFG}"
        fi
    fi
fi

export DISPLAY=:0
rm -f /tmp/.X0-lock /tmp/.X11-unix/X0

Xvfb :0 -screen 0 1280x960x24 -nolisten tcp &
XVFB_PID=$!

for _ in $(seq 1 30); do
    if [ -S /tmp/.X11-unix/X0 ]; then
        break
    fi
    sleep 0.2
done

fluxbox >/dev/null 2>&1 &
FLUXBOX_PID=$!

x11vnc -display :0 -forever -nopw -shared -listen 127.0.0.1 -rfbport 5900 -xkb -quiet &
VNC_PID=$!

websockify --web /usr/share/novnc 0.0.0.0:6080 127.0.0.1:5900 >/dev/null 2>&1 &
WS_PID=$!

socat TCP-LISTEN:5557,fork,reuseaddr TCP:127.0.0.1:5555 &
SOCAT_PID=$!

EMU_PID=""
cleanup() {
    echo "Shutting down Android emulator..."
    if [ -n "${EMU_PID}" ] && kill -0 "${EMU_PID}" 2>/dev/null; then
        adb -s emulator-5554 emu kill >/dev/null 2>&1 || kill -TERM "${EMU_PID}" 2>/dev/null || true
        wait "${EMU_PID}" 2>/dev/null || true
    fi
    kill "${SOCAT_PID}" "${WS_PID}" "${VNC_PID}" "${FLUXBOX_PID}" "${XVFB_PID}" 2>/dev/null || true
}
trap cleanup SIGTERM SIGINT

echo "Starting emulator '${AVD_NAME}' (GPU=${EMU_GPU:-swiftshader_indirect})..."
emulator \
    -avd "${AVD_NAME}" \
    -gpu "${EMU_GPU:-swiftshader_indirect}" \
    -no-audio \
    -no-boot-anim \
    -camera-back none \
    -camera-front none \
    -memory "${EMU_MEMORY:-4096}" \
    -cores "${EMU_CORES:-4}" &
EMU_PID=$!

wait "${EMU_PID}"
