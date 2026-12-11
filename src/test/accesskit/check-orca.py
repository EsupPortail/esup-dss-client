#!/usr/bin/python3
"""Private D-Bus/Xvfb session only. Synthetic data, no server or saved account."""
import ctypes
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import gi
gi.require_version("Atspi", "2.0")
from gi.repository import Atspi, GLib

root = Path(__file__).resolve().parents[3]
output = root / "target/accesskit-prototype/evidence"
output.mkdir(parents=True, exist_ok=True)
java = Path(os.environ["A11Y_JAVA"]).resolve()
classpath = ":".join([str(root / "target/test-classes"), str(root / "target/classes"),
                      (root / "target/a11y-classpath.txt").read_text().strip()])
events, nodes, results, errors = [], [], [], []
loop = GLib.MainLoop()
started = time.monotonic()
phase = 0
app = None


def event_received(event, *unused):
    try:
        events.append({"type": event.type, "name": event.source.get_name(), "role": event.source.get_role_name()})
    except GLib.Error:
        pass


def walk(obj, depth=0):
    if depth > 12:
        return
    obj.clear_cache()
    name = obj.get_name()
    role = obj.get_role_name()
    nodes.append((obj, name, role))
    for i in range(min(obj.get_child_count(), 60)):
        child = obj.get_child_at_index(i)
        if child:
            walk(child, depth + 1)


def find(name):
    return next(obj for obj, label, role in nodes if label == name)


def key(keysym, shift=False):
    x11 = ctypes.CDLL("libX11.so.6")
    xtst = ctypes.CDLL("libXtst.so.6")
    x11.XOpenDisplay.restype = ctypes.c_void_p
    x11.XKeysymToKeycode.argtypes = [ctypes.c_void_p, ctypes.c_ulong]
    x11.XKeysymToKeycode.restype = ctypes.c_uint
    x11.XFlush.argtypes = [ctypes.c_void_p]
    x11.XCloseDisplay.argtypes = [ctypes.c_void_p]
    xtst.XTestFakeKeyEvent.argtypes = [ctypes.c_void_p, ctypes.c_uint, ctypes.c_int, ctypes.c_ulong]
    display = x11.XOpenDisplay(None)
    assert display, "Cannot open test X11 display"
    code = x11.XKeysymToKeycode(display, keysym)
    shift_code = x11.XKeysymToKeycode(display, 0xffe1)
    if shift:
        assert xtst.XTestFakeKeyEvent(display, shift_code, 1, 0)
    assert xtst.XTestFakeKeyEvent(display, code, 1, 0)
    assert xtst.XTestFakeKeyEvent(display, code, 0, 0)
    if shift:
        assert xtst.XTestFakeKeyEvent(display, shift_code, 0, 0)
    x11.XFlush(display)
    x11.XCloseDisplay(display)


def tick():
    global phase
    try:
        if phase == 12:
            if app.poll() is None:
                if time.monotonic() - started > 35:
                    raise AssertionError("Native adapter did not shut down")
                return True
            assert app.returncode == 0, "Prototype failed during native adapter shutdown"
            results.append("Escape closes JavaFX window and releases native adapter")
            loop.quit()
            return False
        if app.poll() is not None:
            raise AssertionError("Prototype exited unexpectedly")
        if time.monotonic() - started > 35:
            raise AssertionError("AT-SPI test timed out")
        nodes.clear()
        walk(Atspi.get_desktop(0))
        if phase == 0:
            if not any(name == "Actualiser" for obj, name, role in nodes):
                return True
            field = find("Collez l'URL d'association fournie dans votre profil esup-signature :")
            assert Atspi.Text.get_text(field, 0, -1) == "https://signature.example.org"
            results.append("field initial value readable via AT-SPI Text")
            assert Atspi.Component.grab_focus(field)
            phase = 1
        elif phase == 1:
            field = find("Collez l'URL d'association fournie dans votre profil esup-signature :")
            assert Atspi.EditableText.set_text_contents(field, "https://édité.example.org/🔑")
            results.append("EditableText.set_text_contents dispatched")
            phase = 2
        elif phase == 2:
            field = find("Collez l'URL d'association fournie dans votre profil esup-signature :")
            assert Atspi.Text.get_text(field, 0, -1) == "https://édité.example.org/🔑"
            results.append("edited JavaFX field value returned through AccessKit")
            button = find("Actualiser")
            assert Atspi.Component.grab_focus(button)
            phase = 3
        elif phase == 3:
            button = find("Actualiser")
            count = Atspi.Action.get_n_actions(button)
            names = [Atspi.Action.get_action_name(button, i) for i in range(count)]
            assert names, "Button exposes no action"
            assert Atspi.Action.do_action(button, 0)
            results.append("button AT-SPI action dispatched: " + str(names))
            phase = 4
        elif phase == 4:
            find("Actualiser (1)")
            key(0xff0d)
            phase = 5
        elif phase == 5:
            find("Actualiser (2)")
            results.append("button activated by Enter with Orca running")
            key(0xffaf)  # Orca desktop binding: click current flat-review item (KP_Divide).
            phase = 9
        elif phase == 9:
            find("Actualiser (3)")
            results.append("Orca KP_Divide command clicked the JavaFX button")
            second = find("https://test.example.org")
            assert Atspi.Component.grab_focus(second)
            phase = 6
        elif phase == 6:
            second = find("https://test.example.org")
            assert second.get_state_set().contains(Atspi.StateType.SELECTED)
            assert second.get_state_set().contains(Atspi.StateType.FOCUSED)
            results.append("list second item selected and focused in JavaFX via AT-SPI")
            phase = 7
        elif phase == 7:
            field = find("Collez l'URL d'association fournie dans votre profil esup-signature :")
            assert Atspi.Component.grab_focus(field)
            assert Atspi.Text.add_selection(field, 0, 5)
            phase = 10
        elif phase == 10:
            field = find("Collez l'URL d'association fournie dans votre profil esup-signature :")
            assert Atspi.Text.get_n_selections(field) == 1
            selection = Atspi.Text.get_selection(field, 0)
            assert (selection.start_offset, selection.end_offset) == (0, 5)
            results.append("text selection roundtrip verified")
            key(0xff09)
            phase = 8
        elif phase == 8:
            assert find("https://test.example.org").get_state_set().contains(Atspi.StateType.FOCUSED)
            results.append("Tab moved from field to list")
            key(0xff09, shift=True)
            phase = 11
        elif phase == 11:
            field = find("Collez l'URL d'association fournie dans votre profil esup-signature :")
            assert field.get_state_set().contains(Atspi.StateType.FOCUSED)
            results.append("Shift+Tab returned from list to field")
            key(0xff1b)
            phase = 12
        return True
    except StopIteration:
        return True  # Wait for the asynchronous FX-thread mutation.
    except Exception as error:
        errors.append(repr(error))
        loop.quit()
        return False


with tempfile.TemporaryDirectory(prefix="esup-accesskit-") as profile:
    env = os.environ.copy()
    env.update(GSETTINGS_BACKEND="memory", XDG_CONFIG_HOME=profile, XDG_SESSION_TYPE="x11", GDK_BACKEND="x11")
    env.pop("WAYLAND_DISPLAY", None)
    env.pop("JAVA_TOOL_OPTIONS", None)  # No ATK wrapper for this experiment.
    env.pop("JDK_JAVA_OPTIONS", None)
    log = output / "orca.log"
    log.unlink(missing_ok=True)
    with (output / "orca.stderr").open("w") as orca_stderr, (output / "java.log").open("w") as java_log:
        orca = subprocess.Popen(["orca", "--user-prefs", profile, "--debug-file", str(log), "--disable", "braille"],
                                env=env, stdout=orca_stderr, stderr=subprocess.STDOUT)
        listener = Atspi.EventListener.new(event_received)
        listener.register("object:state-changed:focused")
        listener.register("object:active-descendant-changed")
        app = subprocess.Popen([str(java), "-Desupdssclient.language=fr",
                                "-Daccesskit.prototype.screenshot=" + str(output / "prototype.png"),
                                "-Daccesskit.prototype.library=" + str(root / "target/accesskit-prototype/libfxaccesskit.so"),
                                "-cp", classpath,
                                "org.esupportail.esupdssclient.accesskit.AccessKitAssociationsPrototype"],
                               env=env, stdout=java_log, stderr=subprocess.STDOUT)
        GLib.timeout_add_seconds(1, tick)
        try:
            loop.run()
        finally:
            for process in [app, orca]:
                if process.poll() is None:
                    process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()

speech = [line.strip() for line in log.read_text(errors="replace").splitlines() if "SPEECH OUTPUT:" in line] if log.exists() else []
for expected in ["Actualiser", "Collez", "https://test.example.org"]:
    if not any(expected in line for line in speech):
        errors.append("Missing Orca utterance: " + expected)
java_text = (output / "java.log").read_text()
if "BUTTON_ACTION count=2" not in java_text:
    errors.append("JavaFX button actions not confirmed")
report = {"test_session": "isolated Xvfb/X11 + private D-Bus; orca --version may describe the host session",
          "accesskit_c": "0.24.0", "accesskit_unix": "0.24.2",
          "javafx": next((line.split("=", 1)[1] for line in java_text.splitlines() if line.startswith("JAVAFX_VERSION=")), "unknown"),
          "java": subprocess.run([str(java), "-version"], capture_output=True, text=True).stderr.strip(),
          "orca": subprocess.run(["orca", "--version"], capture_output=True, text=True).stdout.strip(),
          "checks": results, "errors": errors, "events": events, "orca_speech_output": speech,
          "tree": [{"name": name, "role": role} for obj, name, role in nodes]}
(output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
assert not errors, errors
print(json.dumps({"result": "PASS", "checks": len(results), "events": len(events), "utterances": len(speech), "evidence": str(output)}))
