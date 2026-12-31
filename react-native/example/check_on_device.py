"""Uses the installed example app on the connected phone or emulator, and checks what it shows."""

import re
import subprocess
import sys
import time

PACKAGE = "io.github.aman0007.noctule.reactnative.example"


def adb(*args):
    return subprocess.run(["adb", *args], check=True, capture_output=True, text=True).stdout


def screen():
    adb("shell", "uiautomator", "dump", "/data/local/tmp/screen.xml")
    return adb("shell", "cat", "/data/local/tmp/screen.xml")


def wait_for(pattern, seconds):
    """The part of the screen that matches, as soon as it is there."""
    deadline = time.time() + seconds
    while True:
        try:
            shown = screen()
        except subprocess.CalledProcessError:
            shown = ""  # The screen was still moving.
        found = re.search(pattern, shown)
        if found:
            return found
        if time.time() > deadline:
            print(adb("logcat", "-d", "-t", "300", "*:W"))
            sys.exit(f"Not on the screen after {seconds} s: {pattern}\n{shown}")
        time.sleep(0.5)


def tap(pattern):
    found = wait_for(pattern + r'[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', 90)
    left, top, right, bottom = map(int, found.groups()[-4:])
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


adb("shell", "pm", "grant", PACKAGE, "android.permission.RECORD_AUDIO")
adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")

# Listening and sending at once: nobody is there, so the text is repeated and then given up.
tap(r'class="android.widget.Switch"')
wait_for(r'class="android.widget.Switch"[^>]*checked="true"', 10)
tap(r'text="(?:Send|SEND)"')
wait_for(r'text="Playing…"', 20)
wait_for(r'text="Trying again \(2\)"', 20)
wait_for(r'text="Nobody replied"', 40)

# Showing a ticket takes the microphone over from listening.
tap(r'text="(?:Show ticket|SHOW TICKET)"')
wait_for(r'text="No gate answered"', 40)
wait_for(r'class="android.widget.Switch"[^>]*checked="false"', 5)

# The ready-made screen opens over the app, closes, and lets go of the microphone.
for button, title, result in (("Ticket|TICKET", "Hold near the gate", "Screen: closed"),
                              ("Gate|GATE", "Ready for tickets", "Let in: 0")):
    tap(rf'text="(?:{button})"')
    wait_for(rf'text="{title}"', 20)
    tap(r'content-desc="Close"')
    wait_for(rf'text="{result}"', 20)
print("The React Native example works on this device.")
