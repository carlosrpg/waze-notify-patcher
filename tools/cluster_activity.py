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
    return 0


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
