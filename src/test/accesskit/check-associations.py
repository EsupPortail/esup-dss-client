#!/usr/bin/python3
"""Private D-Bus/Xvfb session only. Synthetic data, no server or saved account."""
import ctypes
import json
import re
import os
from pathlib import Path
import subprocess
import tempfile
import time
import gi
gi.require_version("Atspi", "2.0")
from gi.repository import Atspi, GLib

root = Path(__file__).resolve().parents[3]
output = root / "target/accesskit-associations-evidence"
output.mkdir(parents=True, exist_ok=True)
java = Path(os.environ["A11Y_JAVA"]).resolve()
classpath = ":".join([str(root / "target/test-classes"), str(root / "target/classes"),
                      (root / "target/a11y-classpath.txt").read_text().strip()])
if os.environ.get("A11Y_APP_JAR"):
    classpath = str(root / "target/test-classes") + ":" + str(Path(os.environ["A11Y_APP_JAR"]).resolve())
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


def command(text):
    app.stdin.write(text + "\n")
    app.stdin.flush()


def click(obj):
    assert Atspi.Action.get_n_actions(obj) > 0
    assert Atspi.Action.do_action(obj, 0)


def named(prefix):
    return next(obj for obj, label, role in nodes if label.startswith(prefix))


def text_value(obj):
    return Atspi.Text.get_text(obj, 0, -1)


def tick():
    global phase
    try:
        if phase == 28:
            if app.poll() is None:
                if time.monotonic() - started > 60: raise AssertionError("Shutdown timeout")
                return True
            assert app.returncode == 0
            results.append("real dialog adapters and connection listeners shut down cleanly")
            loop.quit()
            return False
        assert app.poll() is None, "Application crashed"
        assert time.monotonic() - started < 60, "AT-SPI test timed out at phase " + str(phase)
        nodes.clear()
        walk(Atspi.get_desktop(0))
        if phase == 0:
            add = find("Ajouter une association")
            assert Atspi.Component.grab_focus(add)
            command("screenshot")
            results.append("real JavaFX association window is exposed")
            phase = 1
        elif phase == 1:
            # Orca's own click command, rather than a direct test Action invocation.
            key(0xffaf)
            phase = 2
        elif phase == 2:
            field = next(obj for obj, name, role in nodes if name == "Collez l'URL d'association fournie dans votre profil esup-signature :" and role in ("text", "entry"))
            assert Atspi.Component.grab_focus(field)
            assert Atspi.EditableText.set_text_contents(field, "invalid-url")
            results.append("pairing dialog opened by Orca; URL field is editable through AT-SPI")
            phase = 3
        elif phase == 3:
            field = next(obj for obj, name, role in nodes if name == "Collez l'URL d'association fournie dans votre profil esup-signature :" and role in ("text", "entry"))
            assert text_value(field) == "invalid-url"
            click(find("Confirmer"))
            phase = 4
        elif phase == 4:
            find("Association impossible")
            results.append("pairing validation error shown through real pairing service")
            # Error prompt uses a Stage; main dialog also has Fermer. Choose active window below.
            close_active()
            phase = 5
        elif phase == 5:
            code = find("Code de validation")
            # There is also a visible Label; select the text input with the same accessible name.
            code = next(obj for obj, name, role in nodes if name == "Code de validation" and role in ("text", "entry"))
            value = text_value(code)
            assert value.isdigit() and len(value) == 6
            assert code.get_state_set().contains(Atspi.StateType.READ_ONLY)
            assert Atspi.Component.grab_focus(code)
            assert not code.get_state_set().contains(Atspi.StateType.EDITABLE)
            results.append("real approval code readable and read-only")
            phase = 6
        elif phase == 6:
            click(find("Actualiser"))
            phase = 7
        elif phase == 7:
            code = next(obj for obj, name, role in nodes if name == "Code de validation" and role in ("text", "entry"))
            assert code.get_state_set().contains(Atspi.StateType.FOCUSED)
            results.append("refresh keeps focus on the existing code field")
            command("revoking")
            phase = 8
        elif phase == 8:
            button = find("Dissocier https://signature.example.org")
            assert not button.get_state_set().contains(Atspi.StateType.ENABLED)
            assert Atspi.Action.get_n_actions(button) == 0
            results.append("revoking state removes the disabled button action")
            command("waiting")
            phase = 9
        elif phase == 9:
            button = find("Dissocier https://signature.example.org")
            if not button.get_state_set().contains(Atspi.StateType.ENABLED): return True
            click(button)
            phase = 10
        elif phase == 10:
            find("Confirmer la dissociation")
            assert not find("Ajouter une association").get_state_set().contains(Atspi.StateType.ENABLED)
            assert Atspi.Action.get_n_actions(find("Ajouter une association")) == 0
            results.append("parent actions are blocked while confirmation is modal")
            click(find("Annuler"))
            results.append("dissociation confirmation cancellation is accessible")
            phase = 11
        elif phase == 11:
            click(find("Dissocier https://signature.example.org"))
            phase = 12
        elif phase == 12:
            find("Confirmer la dissociation")
            click(find("Dissocier"))
            phase = 13
        elif phase == 13:
            forget = find("Oublier https://signature.example.org sur ce poste")
            assert Atspi.Component.grab_focus(forget)
            click(forget)
            phase = 14
        elif phase == 14:
            find("Oublier l'association sur ce poste ?")
            click(find("Oublier sur ce poste"))
            phase = 15
        elif phase == 15:
            assert not any(name == "Dissocier https://signature.example.org" for obj, name, role in nodes)
            find("Dissocier https://test.example.org")
            results.append("confirmed dissociation and local forgetting invoke existing manager methods; removed controls disappear")
            command("many")
            phase = 21
        elif phase == 21:
            # AccessKit exposes the viewport and adjacent offscreen children. Walk through
            # successive rows as a screen reader does, rather than expecting distant rows.
            candidates = [(obj, name) for obj, name, role in nodes if name.startswith("Instance esup-signature : https://extra-")]
            if not candidates: return True
            last, name = sorted(candidates, key=lambda pair: pair[1])[-1]
            assert Atspi.Component.scroll_to(last, Atspi.ScrollType.ANYWHERE)
            assert Atspi.Component.grab_focus(last)
            if "extra-7.example.org" in name: phase = 22
        elif phase == 22:
            last = named("Instance esup-signature : https://extra-7.example.org")
            assert last.get_state_set().contains(Atspi.StateType.FOCUSED)
            container = next(obj for obj, name, role in nodes if name == "Associations à esup-signature" and role == "panel")
            box = Atspi.Component.get_extents(last, Atspi.CoordType.SCREEN)
            viewport = Atspi.Component.get_extents(container, Atspi.CoordType.SCREEN)
            assert box.height > 0 and box.y >= viewport.y and box.y < viewport.y + viewport.height
            results.append("offscreen association scrolls into view and receives focus through AT-SPI")
            command("approval")
            phase = 16
        elif phase == 16:
            code = next(obj for obj, name, role in nodes if name == "Code de validation" and role in ("text", "entry"))
            assert text_value(code) == "123456"
            click(find("Copier le code"))
            phase = 17
        elif phase == 17:
            command("clipboard")
            close_active()
            command("empty")
            phase = 18
        elif phase == 18:
            find("Bienvenue dans Esup-DSS-Client")
            results.append("empty-state instructions remain accessible")
            close_active()
            phase = 19
        elif phase == 19:
            command("reopen")
            phase = 20
        elif phase == 20:
            add = find("Ajouter une association")
            assert Atspi.Component.grab_focus(add)
            results.append("window can be closed and reopened without stale adapter")
            command("quit")
            phase = 28
        return True
    except StopIteration:
        return True
    except Exception as error:
        errors.append("phase " + str(phase) + ": " + repr(error))
        loop.quit()
        return False


def close_active():
    # Window state belongs to the top-level AccessKit frame; its children are flattened controls.
    candidates = []
    for obj, label, role in nodes:
        if role in ("frame", "dialog") and obj.get_state_set().contains(Atspi.StateType.ACTIVE):
            for i in range(obj.get_child_count()):
                child = obj.get_child_at_index(i)
                if child.get_name() == "Fermer": candidates.append(child)
    if not candidates: raise StopIteration()
    click(candidates[-1])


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
        app = subprocess.Popen([str(java), "-Xcheck:jni", "-Desupdssclient.language=fr",
                                "-Desup.probe.screenshot=" + str(output / "associations.png"),
                                "-cp", classpath,
                                "org.esupportail.esupdssclient.accessibility.AssociationsAccessKitProbe"],
                               env=env, stdin=subprocess.PIPE, text=True, stdout=java_log, stderr=subprocess.STDOUT)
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
for expected in ["Ajouter une association", "Collez", "Code de validation"]:
    if not any(expected in line for line in speech):
        errors.append("Missing Orca utterance: " + expected)
java_text = (output / "java.log").read_text()
for expected in ["REFRESH_ACTION", "REVOKE_ACTION one", "FORGET_ACTION one", "AccessKit enabled", "REMAINING_LISTENERS=0", "COPIED_CODE=123456"]:
    if expected not in java_text: errors.append("Missing JavaFX/service trace: " + expected)
jni_warnings = re.findall(r"(WARNING in native method:[^\n]+)\n\s+at ([^\n]+)", java_text)
# The bundled JavaFX GTK clipboard has its own JNI warnings when copying. Preserve
# these in the report; reject all other JNI warning origins, including our bridge.
for warning, origin in jni_warnings:
    if not origin.startswith("com.sun.glass.ui.gtk.GtkSystemClipboard.pushToSystem"):
        errors.append("Unexpected JNI warning: " + warning + " at " + origin)
if "FATAL ERROR in native method" in java_text:
    errors.append("JNI validation reported a fatal error")
report = {"test_session": "isolated Xvfb/X11 + private D-Bus; orca --version may describe the host session",
          "accesskit_c": "0.24.0", "accesskit_unix": "0.24.2",
          "javafx": next((line.split("=", 1)[1] for line in java_text.splitlines() if line.startswith("JAVAFX_VERSION=")), "unknown"),
          "java": subprocess.run([str(java), "-version"], capture_output=True, text=True).stderr.strip(),
          "orca": subprocess.run(["orca", "--version"], capture_output=True, text=True).stdout.strip(),
          "checks": results, "errors": errors, "upstream_javafx_jni_warnings": jni_warnings, "events": events, "orca_speech_output": speech,
          "tree": [{"name": name, "role": role} for obj, name, role in nodes]}
(output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
assert not errors, errors
print(json.dumps({"result": "PASS", "checks": len(results), "events": len(events), "utterances": len(speech), "evidence": str(output)}))
