import hashlib
import hmac
import json
import os
import re
import socket
import subprocess
import threading
import tkinter as tk
from tkinter import filedialog
from typing import Any, Optional
import cv2
import keyboard
import pystray
from PIL import Image, ImageDraw

CONFIG_DIR = os.path.join(os.getenv("APPDATA", "."), "OfflinePhoneLock")
CONFIG_PATH = os.path.join(CONFIG_DIR, "config.json")
UDP_DISCOVERY_PORT = 45678
HOTKEY = "ctrl+alt+l"

config: dict[str, Any] = {
    "secret": None,
    "uuid": "8ce255c0-200a-11e0-ac64-0800200c9a66",
    "bt_mac": None,
    "bt_channel": None,
}
discovered_wifi: dict[str, Any] = {"ip": None, "port": None}


def load_config():
    if os.path.exists(CONFIG_PATH):
        with open(CONFIG_PATH, "r", encoding="utf-8") as f:
            config.update(json.load(f))
    print(f"[Config] Loaded from {CONFIG_PATH}")
    print(f"[Config] Cached BT MAC: {config.get('bt_mac')} | Cached BT Channel: {config.get('bt_channel')}")


def save_config():
    os.makedirs(CONFIG_DIR, exist_ok=True)
    with open(CONFIG_PATH, "w", encoding="utf-8") as f:
        json.dump(config, f, indent=2)


def parse_and_save_qr(data: str) -> bool:
    try:
        parsed = json.loads(data)
        if "secret" in parsed and "uuid" in parsed:
            config["secret"] = parsed["secret"]
            config["uuid"] = parsed["uuid"]
            save_config()
            return True
    except Exception:
        pass
    return False


def get_windows_gateways() -> list[str]:
    try:
        out = subprocess.check_output(
            "ipconfig", text=True, encoding="utf-8", errors="ignore", creationflags=subprocess.CREATE_NO_WINDOW
        )
        return re.findall(r"Default Gateway[.\s]*:\s*(\d+\.\d+\.\d+\.\d+)", out)
    except Exception:
        return []


def get_connected_bt_macs() -> list[str]:
    """Extracts ONLY currently connected Bluetooth device MACs using Windows AEP IsConnected property."""
    ps_script = r"""
    Get-PnpDevice -Class Bluetooth | Where-Object { $_.InstanceId -like 'BTHENUM\DEV_*' } | ForEach-Object {
        $prop = Get-PnpDeviceProperty -InstanceId $_.InstanceId -KeyName '{83DA6326-97A6-4088-9453-A1923F573B29} 15' -ErrorAction SilentlyContinue
        if ($prop -and $prop.Data -eq $true) {
            $_.InstanceId
        }
    }
    """
    try:
        out = subprocess.check_output(
            ["powershell", "-NoProfile", "-Command", ps_script],
            text=True,
            encoding="utf-8",
            errors="ignore",
            creationflags=subprocess.CREATE_NO_WINDOW
        )
        raw_macs = set(re.findall(r"DEV_([0-9A-Fa-f]{12})", out))
        formatted = []
        for raw in raw_macs:
            mac = ":".join(raw[i:i+2].upper() for i in range(0, 12, 2))
            if mac != "00:00:00:00:00:00":
                formatted.append(mac)
        return formatted
    except Exception as e:
        print(f"[BT Discovery Error] {e}", flush=True)
        return []


def listen_for_udp_beacon():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.settimeout(2.0)
    sock.bind(("", UDP_DISCOVERY_PORT))
    print(f"[Wi-Fi/Hotspot] Listening for UDP beacons on port {UDP_DISCOVERY_PORT}...")

    while True:
        for gw in get_windows_gateways():
            try:
                sock.sendto(b"DISCOVER_OFFLINE_LOCK", (gw, UDP_DISCOVERY_PORT))
            except Exception:
                pass

        try:
            data, addr = sock.recvfrom(256)
            sender_ip, _ = addr
            msg = data.decode("utf-8").strip()
            if msg.startswith("OFFLINE_LOCK_HERE:"):
                _, port_str = msg.split(":", 1)
                port_num = int(port_str)
                if discovered_wifi["ip"] != sender_ip or discovered_wifi["port"] != port_num:
                    print(f"[Wi-Fi/Hotspot] Phone found -> IP: {sender_ip} | TCP Port: {port_num}", flush=True)
                discovered_wifi["ip"] = sender_ip
                discovered_wifi["port"] = port_num
        except socket.timeout:
            pass
        except Exception as e:
            print(f"[UDP Error] {e}")


def pair_via_qr(icon=None):
    def worker():
        detector = cv2.QRCodeDetector()
        cap = cv2.VideoCapture(0)
        paired = False

        if cap.isOpened():
            while True:
                ret, frame = cap.read()
                if not ret:
                    break
                data, _, _ = detector.detectAndDecode(frame)
                if data and parse_and_save_qr(data):
                    paired = True
                    break
                cv2.imshow("Hold Phone QR Code to Camera (Press Q to Cancel)", frame)
                if cv2.waitKey(1) & 0xFF == ord("q"):
                    break
            cap.release()
            cv2.destroyAllWindows()

        if not paired:
            root = tk.Tk()
            root.withdraw()
            img_path = filedialog.askopenfilename(
                title="Select Screenshot of Android Pairing QR Code",
                filetypes=[("Image Files", "*.png *.jpg *.jpeg *.bmp")]
            )
            root.destroy()
            if img_path:
                img = cv2.imread(img_path)
                if img is not None:
                    data, _, _ = detector.detectAndDecode(img)
                    if data and parse_and_save_qr(data):
                        paired = True

        if paired:
            notify(icon, "Pairing Complete", "Phone secret saved securely!")
        else:
            notify(icon, "Pairing Cancelled", "No valid pairing QR code detected.")

    threading.Thread(target=worker, daemon=True).start()


def sign_challenge(nonce_hex: str) -> str:
    return hmac.new(
        str(config["secret"]).encode("utf-8"),
        nonce_hex.encode("utf-8"),
        hashlib.sha256
    ).hexdigest()


def lock_via_wifi() -> bool:
    ip: Optional[str] = discovered_wifi["ip"]
    port: Optional[int] = discovered_wifi["port"]
    if not ip or not port or not config["secret"]:
        print("[Wi-Fi/Hotspot] No active phone IP/port discovered yet.")
        return False
    print(f"[Wi-Fi/Hotspot] Trying IP: {ip} | TCP Port: {port}...")
    try:
        with socket.create_connection((ip, port), timeout=2.0) as s:
            f = s.makefile("rw", encoding="utf-8", newline="\n")
            challenge = f.readline().strip()
            if not challenge.startswith("CHALLENGE:"):
                return False
            _, nonce = challenge.split(":", 1)
            f.write(f"LOCK:{sign_challenge(nonce)}\n")
            f.flush()
            if f.readline().strip() == "LOCKED":
                print(f"[Wi-Fi/Hotspot] SUCCESS -> Locked at IP: {ip} | Port: {port}")
                return True
    except Exception as e:
        print(f"[Wi-Fi/Hotspot] Failed at {ip}:{port} ({e})")
    return False


def _try_bt_connect(mac: str, channel: int) -> bool:
    try:
        with socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM) as s:
            s.settimeout(1.5)
            s.connect((mac, channel))
            f = s.makefile("rw", encoding="utf-8", newline="\n")
            challenge = f.readline().strip()
            if not challenge.startswith("CHALLENGE:"):
                return False
            _, nonce = challenge.split(":", 1)
            f.write(f"LOCK:{sign_challenge(nonce)}\n")
            f.flush()
            return f.readline().strip() == "LOCKED"
    except Exception:
        return False


def lock_via_bluetooth() -> bool:
    if not config["secret"]:
        return False

    connected_macs = get_connected_bt_macs()
    print(f"[Bluetooth] Currently connected MACs: {connected_macs}", flush=True)

    if not connected_macs:
        print("[Bluetooth] No connected Bluetooth devices found.", flush=True)
        return False

    # 1. Fast path: Try cached MAC & RFCOMM channel if that MAC is currently connected
    cached_mac = config.get("bt_mac")
    cached_ch = config.get("bt_channel")
    if cached_mac and cached_ch and cached_mac in connected_macs:
        print(f"[Bluetooth] Trying cached connected MAC: {cached_mac} | RFCOMM Channel: {cached_ch}...", flush=True)
        if _try_bt_connect(cached_mac, int(cached_ch)):
            print(f"[Bluetooth] SUCCESS -> Locked at MAC: {cached_mac} | RFCOMM Channel: {cached_ch}", flush=True)
            return True
        print(f"[Bluetooth] Cached channel {cached_ch} did not respond. Re-scanning channels...", flush=True)

    # 2. Scan RFCOMM channels 1-30 ONLY on actively connected Bluetooth MACs
    for mac in connected_macs:
        print(f"[Bluetooth] Probing connected MAC: {mac} across RFCOMM channels 1-30...", flush=True)
        for channel in range(1, 31):
            if _try_bt_connect(mac, channel):
                config["bt_mac"] = mac
                config["bt_channel"] = channel
                save_config()
                print(f"[Bluetooth] FOUND & LOCKED -> MAC: {mac} | RFCOMM Channel: {channel} (Saved to config)", flush=True)
                return True

    print("[Bluetooth] Phone unreachable across connected Bluetooth devices.", flush=True)
    return False


def trigger_lock(icon=None):
    if not config["secret"]:
        notify(icon, "Not Paired", "Right-click tray icon and choose 'Pair Phone (Scan QR)'.")
        return

    def worker():
        print("\n--- Triggering Phone Lock ---")
        if lock_via_wifi():
            notify(icon, "Phone Locked", f"Locked via Wi-Fi ({discovered_wifi['ip']}:{discovered_wifi['port']})")
        elif lock_via_bluetooth():
            notify(icon, "Phone Locked", f"Locked via Bluetooth ({config['bt_mac']} Ch {config['bt_channel']})")
        else:
            notify(icon, "Lock Failed", "Phone unreachable on Wi-Fi, Hotspot, or Bluetooth")

    threading.Thread(target=worker, daemon=True).start()


def notify(icon, title, msg):
    print(f"[{title}] {msg}", flush=True)
    if icon:
        try:
            icon.notify(msg, title)
        except Exception:
            pass


def create_tray_icon():
    img = Image.new("RGB", (64, 64), color=(220, 53, 69))
    draw = ImageDraw.Draw(img)
    draw.rectangle((18, 28, 46, 52), fill="white")
    draw.arc((22, 12, 42, 34), start=180, end=0, fill="white", width=4)
    return img


def main():
    load_config()
    print(f"[Startup] Paired Bluetooth MACs on PC: {get_connected_bt_macs()}", flush=True)

    # 1. Start UDP Wi-Fi / Hotspot discovery thread
    threading.Thread(target=listen_for_udp_beacon, daemon=True).start()
    print("[Startup] UDP Wi-Fi/Hotspot listener thread started.", flush=True)

    # 2. Build system tray icon
    icon = pystray.Icon(
        "OfflinePhoneLock",
        create_tray_icon(),
        "Offline Phone Lock (Ctrl+Alt+L)",
        menu=pystray.Menu(
            pystray.MenuItem("Lock Phone Now (Ctrl+Alt+L)", lambda: trigger_lock(icon), default=True),
            pystray.MenuItem("Pair Phone (Scan QR)", lambda: pair_via_qr(icon)),
            pystray.MenuItem("Reset Bluetooth Cache", lambda: (
                config.update({"bt_mac": None, "bt_channel": None}),
                save_config(),
                notify(icon, "Bluetooth Cache Cleared", "Next lock will re-scan paired devices.")
            )),
            pystray.MenuItem("Exit", lambda: icon.stop())
        )
    )

    # 3. Register global hotkey BEFORE starting tray loop
    try:
        keyboard.add_hotkey(HOTKEY, lambda: trigger_lock(icon))
        print(f"[Startup] Global hotkey '{HOTKEY.upper()}' registered!", flush=True)
    except Exception as e:
        print(f"[Startup Warning] Hotkey failed ({e}) - use tray icon menu instead.", flush=True)

    if not config["secret"]:
        print("[Startup] No secret found in config. Opening QR pairing...", flush=True)
        pair_via_qr(icon)

    print("[Startup] Starting system tray icon (Look in bottom-right Windows taskbar ^ arrow)...", flush=True)
    icon.run()
    print("[Shutdown] Tray icon exited.", flush=True)


if __name__ == "__main__":
    main()