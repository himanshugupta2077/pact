#!/usr/bin/env python3
"""Pairs Pact with the phone's wireless debugging, once. Called by `pact-unlock pair`.

Opens Developer options > Wireless debugging > Pair device with pairing code on the phone,
reads the code and port off the screen and hands them to Pact over USB.
"""
import re
import subprocess
import sys
import time


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True).stdout


def screen():
    adb("shell", "uiautomator", "dump", "/sdcard/pact-ui.xml")
    return adb("shell", "cat", "/sdcard/pact-ui.xml")


def nodes(xml):
    pat = r'<node [^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
    for m in re.finditer(pat, xml):
        x1, y1, x2, y2 = map(int, m.groups()[1:])
        yield m.group(1), ((x1 + x2) // 2, (y1 + y2) // 2)


def tap(label, scrolls=10):
    for _ in range(scrolls):
        for text, (x, y) in nodes(screen()):
            if text == label:
                adb("shell", "input", "tap", str(x), str(y))
                time.sleep(1.5)
                return True
        adb("shell", "input", "swipe", "540", "1800", "540", "800", "300")
        time.sleep(0.7)
    return False


def main():
    adb("shell", "settings", "put", "global", "adb_wifi_enabled", "1")
    time.sleep(2)
    adb("shell", "am", "start", "-a", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
    time.sleep(2)
    if not tap("Wireless debugging"):
        sys.exit("Couldn't find Wireless debugging in Developer options.")
    if not tap("Pair device with pairing code", scrolls=3):
        sys.exit("Couldn't open the pairing dialog. If the phone asks to allow wireless "
                 "debugging on this network, tap Always allow, then run this again.")
    texts = [t for t, _ in nodes(screen())]
    code = next((t for t in texts if re.fullmatch(r"\d{6}", t)), None)
    addr = next((t for t in texts if re.fullmatch(r"[\d.]+:\d+", t)), None)
    if not code or not addr:
        sys.exit("Couldn't read the pairing code from the screen.")
    port = addr.rsplit(":", 1)[1]
    out = adb("shell", "am", "broadcast", "-n", "app.pact/.enforce.UsbControl", "-a", "app.pact.PAIR",
              "--es", "host", "127.0.0.1", "--ei", "port", port, "--es", "code", code)
    adb("shell", "input", "keyevent", "BACK")
    adb("shell", "input", "keyevent", "HOME")
    adb("shell", "settings", "put", "global", "adb_wifi_enabled", "0")
    m = re.search(r'data="(.*)"', out, re.S)
    print(m.group(1) if m else out.strip())


if __name__ == "__main__":
    main()
