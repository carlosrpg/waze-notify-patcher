"""Add ClusterMainActivity, the window QuickSettings opens on the instrument cluster, to a decoded Waze.

Usage: python -I cluster_activity.py <decoded-dir>

It is Waze's map screen (a subclass of com.waze.MainActivity, made non-final for it) declared with a standard launch
mode (assemble.py adds the manifest entry, a copy of MainActivity's). MainActivity is singleTask: a second window
started through it lands on Waze's own task, wherever that task was started from (launcher, dock, notification),
and moves it. A class of its own opened as a document task is matched only by itself, so Waze's own window stays on
the centre display and a repeat send reuses the cluster window. Fails if MainActivity is missing or has no public
no-argument constructor. Idempotent.
"""
import glob
import os
import re
import sys

NAME = "com/carlosrpg/wazenotify/ClusterMainActivity"


def main(decoded):
    hits = glob.glob(os.path.join(decoded, "smali*", "com", "waze", "MainActivity.smali"))
    assert len(hits) == 1, f"com/waze/MainActivity.smali: {len(hits)} copies"
    path = hits[0]
    text = open(path, encoding="utf-8").read()
    assert re.search(r"^\.method public constructor <init>\(\)V$", text, re.M), "MainActivity has no public <init>()V"
    text, n = re.subn(r"^\.class public final (Lcom/waze/MainActivity;)$", r".class public \1", text, count=1, flags=re.M)
    assert n == 1 or re.search(r"^\.class public Lcom/waze/MainActivity;$", text, re.M), "MainActivity class line not found"
    open(path, "w", encoding="utf-8", newline="\n").write(text)
    out = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(path))), *NAME.split("/")) + ".smali"
    os.makedirs(os.path.dirname(out), exist_ok=True)
    open(out, "w", encoding="utf-8", newline="\n").write(
        f".class public L{NAME};\n.super Lcom/waze/MainActivity;\n.source \"ClusterMainActivity.java\"\n\n"
        ".method public constructor <init>()V\n    .locals 0\n\n"
        "    invoke-direct {p0}, Lcom/waze/MainActivity;-><init>()V\n\n    return-void\n.end method\n")
    print(f"ClusterMainActivity added next to {os.path.relpath(path, decoded)} (made non-final)")
    koin_scope(decoded)
    app_nav_host(decoded)
    alert_callbacks(decoded)
    alert_sounds(decoded)
    nav_box_width(decoded)
    return 0


# Each window's main screen has its own popup state holder; every holder whose callbacks are enabled tells a shown
# alert so, and that starts the alert's sound in Waze's native code: with two windows each alert was announced twice.
# Waze turns a holder's callbacks off itself on the phone while a car screen shows. The holder (found by its
# "callbacksEnabled=" log line, written by the flag's setter) reads the flag through ClusterLayout.alertCallbacks.
CALLBACKS_LOG = '"state holder callbacks state changed callbacksEnabled="'
ALERT_CALLBACKS = "Lcom/carlosrpg/wazenotify/ClusterLayout;->alertCallbacks(Ljava/lang/Object;Z)Z"


def alert_callbacks(decoded):
    hits = []
    for p in glob.glob(os.path.join(decoded, "smali*", "com", "waze", "**", "*.smali"), recursive=True):
        text = open(p, encoding="utf-8").read()
        if CALLBACKS_LOG in text:
            hits.append((p, text))
    assert len(hits) == 1, f"popup state holder: {len(hits)} classes"
    p, text = hits[0]
    if ALERT_CALLBACKS in text:
        return
    cls = re.search(r"^\.class [^\n]*?(L[^;]+;)", text, re.M).group(1)
    setter = [m.group(1) for m in re.finditer(r"^\.method public final \w+\(Z\)V\n(.*?)^\.end method", text, re.M | re.S)
              if CALLBACKS_LOG in m.group(1)]
    assert len(setter) == 1, f"popup state holder flag setter: {len(setter)}"
    flag = re.findall(r"iput-boolean p1, p0, " + re.escape(cls) + r"->(\w+):Z", setter[0])
    assert len(set(flag)) == 1, f"popup state holder flag field: {flag}"
    gap = r"(?:[ \t]*(?:\.line \d+)?\n)*"
    getter = re.compile(r"^(\.method public final \w+\(\)Z\n)[ \t]*\.locals \d+\n" + gap + r"[ \t]*iget-boolean p0, p0, "
                        + re.escape(f"{cls}->{flag[0]}:Z") + r"\n" + gap + r"[ \t]*return p0\n(?=\.end method)", re.M)
    text, n = getter.subn(lambda m: m.group(1) + f"    .locals 1\n\n    iget-boolean v0, p0, {cls}->{flag[0]}:Z\n\n"
                          f"    invoke-static {{p0, v0}}, {ALERT_CALLBACKS}\n\n    move-result v0\n\n    return v0\n", text)
    assert n == 1, f"popup state holder flag getter: {n}"
    open(p, "w", encoding="utf-8", newline="\n").write(text)
    print(f"alert callbacks: the cluster window's popups never start an alert's sound ({os.path.relpath(p, decoded)})")



# Waze's turn box is a View that the NavigationInstructionsBar composable puts in an AndroidView filling its column;
# on the cluster that column is wider than the box should show. The AndroidView's modifier passes through
# ClusterLayout.navBoxModifier, which caps the width in a window on the cluster.
NAV_BAR_TRACE = "NavigationInstructionsBar (NavigationInstructionsBar.kt"
ANDROID_VIEW = re.compile(r"^([ \t]*)invoke-static/range \{v(\d+) \.\. v\d+\}, Landroidx/compose/ui/viewinterop/AndroidView_androidKt;"
                          r"->AndroidView\(L[^;]+;Landroidx/compose/ui/Modifier;L[^;]+;Landroidx/compose/runtime/Composer;II\)V$", re.M)
NAV_BOX = "Lcom/carlosrpg/wazenotify/ClusterLayout;->navBoxModifier(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"


def nav_box_width(decoded):
    hits = []
    for p in glob.glob(os.path.join(decoded, "smali*", "com", "waze", "main_screen", "**", "*.smali"), recursive=True):
        text = open(p, encoding="utf-8").read()
        if NAV_BAR_TRACE in text:
            hits += [(p, text, m) for m in re.finditer(r"^\.method .*?^\.end method", text, re.M | re.S) if NAV_BAR_TRACE in m.group(0)]
    assert len(hits) == 1, f"NavigationInstructionsBar composable: {len(hits)} methods"
    p, text, m = hits[0]
    if NAV_BOX in m.group(0):
        return
    calls = list(ANDROID_VIEW.finditer(m.group(0)))
    assert len(calls) == 1, f"NavigationInstructionsBar AndroidView calls: {len(calls)}"
    c = calls[0]
    ind, mod = c.group(1), int(c.group(2)) + 1   # the call's registers: factory, modifier, update, composer, ...
    ins = (f"{ind}invoke-static/range {{v{mod} .. v{mod + 2}}}, {NAV_BOX}\n{ind}move-result-object v{mod}\n"
           f"{ind}check-cast v{mod}, Landroidx/compose/ui/Modifier;\n\n")
    at = m.start() + c.start()
    text = text[:at] + ins + text[at:]
    open(p, "w", encoding="utf-8", newline="\n").write(text)
    print(f"turn box: width capped on the cluster ({os.path.relpath(p, decoded)})")



# Each window's alert popup, as it shows, calls AlerterNativeManager's onAlertStartNTV and playSoundNTV for its alert
# (and playZoneAlertExitSoundNTV as a zone ends): with the cluster window open every alert (speed trap, bump, pothole)
# was announced twice. Every call site of those JNI methods (stable names) goes through AlertOnce, which lets one call
# per alert through.
ALERTER = "Lcom/waze/alerters/AlerterNativeManager;->"
ALERT_SOUNDS = {
    "onAlertStartNTV([B)V": "onAlertStart(Ljava/lang/Object;[B)V",
    "playSoundNTV([B)V": "playSound(Ljava/lang/Object;[B)V",
    "playZoneAlertExitSoundNTV()V": "playZoneAlertExitSound(Ljava/lang/Object;)V",
}


def alert_sounds(decoded):
    done = {k: 0 for k in ALERT_SOUNDS}
    for p in glob.glob(os.path.join(decoded, "smali*", "com", "waze", "**", "*.smali"), recursive=True):
        text = open(p, encoding="utf-8").read()
        if ALERTER not in text and "Lcom/carlosrpg/wazenotify/AlertOnce;->" not in text:
            continue
        new = text
        for native, ours in ALERT_SOUNDS.items():
            new = re.sub(r"invoke-virtual (\{[pv0-9, ]+\}), " + re.escape(ALERTER + native),
                         lambda m: f"invoke-static {m.group(1)}, Lcom/carlosrpg/wazenotify/AlertOnce;->{ours}", new)
            done[native] += new.count("Lcom/carlosrpg/wazenotify/AlertOnce;->" + ours)
        if new != text:
            open(p, "w", encoding="utf-8", newline="\n").write(new)
    missing = [k for k, n in done.items() if n == 0]
    assert not missing, f"alert sound call sites not found: {missing}"
    print(f"alert sounds: one per alert across windows ({done})")

# Waze's in-app navigation (side menu, search, ...) opens its screens in one fragment manager, kept in a static field
# that each window's navigation host fragment overwrites with its own as it is created: the cluster window, created
# after Waze's own, would take it. The host fragment (found by its "MobileCoordinatorCreator" scope name) registers the
# manager ClusterLayout.appNavHost returns: the one already registered when the fragment is in a cluster window.
APP_NAV_PREV = re.compile(r"^\s*invoke-static \{\}, (L[^;]+;)->(\w+)\(\)(L[^;]+;)\n(?:\s*(?:\.line \d+)?\n)*\s*move-result-object (\w+)\n", re.M)
APP_NAV_HOST = "Lcom/carlosrpg/wazenotify/ClusterLayout;->appNavHost(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"


def app_nav_host(decoded):
    hits = []
    for p in glob.glob(os.path.join(decoded, "smali*", "com", "waze", "**", "*.smali"), recursive=True):
        text = open(p, encoding="utf-8").read()
        if '"MobileCoordinatorCreator"' not in text:
            continue
        m = re.search(r"^\.method public final onCreate\(Landroid/os/Bundle;\)V\n(.*?)^\.end method", text, re.M | re.S)
        if not m:
            continue
        prev = APP_NAV_PREV.search(m.group(1))
        if not prev:
            continue
        holder, fm_type, prev_reg = prev.group(1), prev.group(3), prev.group(4)
        reg = re.search(r"^(\s*)invoke-static \{(\w+)\}, " + re.escape(holder) + r"->\w+\(" + re.escape(fm_type) + r"\)V$",
                        m.group(1), re.M)
        if reg:
            hits.append((p, m, reg, prev_reg, fm_type))
    assert len(hits) == 1, f"app navigation host fragment: {len(hits)} candidates"
    p, m, reg, prev_reg, fm_type = hits[0]
    text = open(p, encoding="utf-8").read()
    if APP_NAV_HOST in m.group(0):
        return
    ind, fm = reg.group(1), reg.group(2)
    for r in (fm, prev_reg):
        assert r.startswith("p") or int(r[1:]) <= 15, "register too high for a short invoke"
    ins = (f"{ind}invoke-static {{p0, {fm}, {prev_reg}}}, {APP_NAV_HOST}\n{ind}move-result-object {fm}\n"
           f"{ind}check-cast {fm}, {fm_type}\n")
    body = m.group(1)[:reg.start()] + ins + m.group(1)[reg.start():]
    text = text[:m.start(1)] + body + text[m.end(1):]
    open(p, "w", encoding="utf-8", newline="\n").write(text)
    print(f"app navigation host: a cluster window keeps the centre one's ({os.path.relpath(p, decoded)})")


# Koin (dependency injection) names an activity's scope after its class, and Waze's definitions are declared for
# MainActivity's: ClusterMainActivity must get that same scope. The scope's type qualifier is built by one static
# helper, (Object) -> Qualifier, from obj.getClass(); its class passes through ClusterLayout.scopeClass first.
QUALIFIER = re.compile(r"^\.method public static final \w+\(Ljava/lang/Object;\)(L[^;]+;)\n(.*?)^\.end method", re.M | re.S)
GET_CLASS = re.compile(r"^(\s*)invoke-virtual \{(\w+)\}, Ljava/lang/Object;->getClass\(\)Ljava/lang/Class;\n(?:\s*(?:\.line \d+)?\n)*\s*move-result-object (\w+)\n", re.M)
SCOPE_CLASS = "Lcom/carlosrpg/wazenotify/ClusterLayout;->scopeClass(Ljava/lang/Class;)Ljava/lang/Class;"


def koin_scope(decoded):
    hits = []
    for p in glob.glob(os.path.join(decoded, "smali*", "**", "*.smali"), recursive=True):
        text = open(p, encoding="utf-8").read()
        if "->getClass()Ljava/lang/Class;" not in text:
            continue
        for m in QUALIFIER.finditer(text):
            q, body = m.group(1), m.group(2)
            if (f"new-instance" in body and re.search(r"new-instance \w+, " + re.escape(q), body)
                    and re.search(re.escape(q) + r"-><init>\(L[^;]+;\)V", body) and GET_CLASS.search(body)
                    and body.count("invoke") <= 6 and re.match(r"^Lorg/[a-z]/", q)):
                hits.append((p, m))
    assert len(hits) == 1, f"Koin scope qualifier helper: {len(hits)} candidates"
    p, m = hits[0]
    text = open(p, encoding="utf-8").read()
    if SCOPE_CLASS in m.group(0):
        return
    g = GET_CLASS.search(m.group(2))
    ind, reg = g.group(1), g.group(3)
    body = m.group(2)[:g.end()] + f"{ind}invoke-static {{{reg}}}, {SCOPE_CLASS}\n{ind}move-result-object {reg}\n" + m.group(2)[g.end():]
    text = text[:m.start(2)] + body + text[m.end(2):]
    # The new method reference can overflow a full dex (65536); the class moves to the last smali dir, which has room
    # (classes load from any of the app's dex).
    rel = os.path.relpath(p, decoded)
    top, inner = rel.split(os.sep, 1)
    last = max((d for d in os.listdir(decoded) if re.fullmatch(r"smali(_classes\d+)?", d)),
               key=lambda d: int(d[13:] or 1) if d != "smali" else 1)
    dest = os.path.join(decoded, last, inner)
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    open(dest, "w", encoding="utf-8", newline="\n").write(text)
    if dest != p:
        os.remove(p)
    print(f"Koin scope qualifier: ClusterMainActivity scoped as MainActivity ({top} -> {last}/{inner})")


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
