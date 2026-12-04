"""Step record for tools/refresh_app3d_newhand.py: lets a refresh redo only what changed.

A full refresh runs every pipeline step on the whole stage. While it runs, each step's
files are traced (an audit hook in a sitecustomize put on PYTHONPATH logs every file the
step opens or lists) and its writes are captured as content hashes. The record (one JSON
plus a zlib content store, outside the phone folder) holds, per step, what it read and
what it wrote.

An incremental refresh reconverts only the named (or changed) clips, then walks the same
steps. A step whose reads are byte-identical to the record is replayed from the store
(deterministic script, same inputs, same outputs). A step that read a changed file runs for
real. Shared JSON files (manifests, fit reports) whose only differences are the changed
clips' own entries do not force a real run: the recorded result is used with those entries
carried over. Anything else that differs (parts.bin, code, a new step) runs for real, so
the result always equals a full refresh, it is only faster when little changed.
"""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import sysconfig
import tempfile
import time
import zlib

VERSION = 2  # 2: module sources count as step reads
SITE = """import os, sys
_log = os.environ.get("APP3D_TRACE")
if _log:
    _busy = [False]
    _seen = set()
    def _app3d_hook(event, args):
        if _busy[0] or event not in ("open", "os.listdir", "os.scandir"):
            return
        p = args[0] if args else None
        if p is None or isinstance(p, int):
            return
        try:
            p = os.path.abspath(os.fsdecode(p))
        except Exception:
            return
        key = event[0] + p
        if key in _seen:
            return
        _seen.add(key)
        _busy[0] = True
        try:
            fd = os.open(_log, os.O_WRONLY | os.O_APPEND | os.O_CREAT, 0o644)
            os.write(fd, (("l" if event != "open" else "o") + "\\t" + p + "\\n").encode("utf8", "surrogateescape"))
            os.close(fd)
        finally:
            _busy[0] = False
    sys.addaudithook(_app3d_hook)
    # A module imported from a valid .pyc never opens its .py, so an edited helper module (say
    # viewer3d/scene_plates.py) would look unchanged. Log every loaded module's source at exit.
    import atexit
    def _app3d_modules():
        for m in list(sys.modules.values()):
            f = getattr(m, "__file__", None)
            if isinstance(f, str) and f.endswith(".py"):
                _app3d_hook("open", (f,))
    atexit.register(_app3d_modules)
"""
SKIP_PREFIXES = tuple(
    p for p in {sys.prefix, sys.base_prefix, sysconfig.get_paths()["stdlib"], "/System/", "/usr/",
                "/Library/Developer/", "/Applications/Xcode", "/dev/", "/private/var/folders/",
                "/var/folders/", os.path.realpath(tempfile.gettempdir())} if p)
JSON_FORMATS = [
    dict(ensure_ascii=False, separators=(",", ":")),
    dict(ensure_ascii=True, separators=(",", ":")),
    dict(ensure_ascii=False, indent=2),
    dict(ensure_ascii=True, indent=2),
    dict(ensure_ascii=False),
    dict(ensure_ascii=True),
]


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class Store:
    """Content-addressed zlib store."""

    def __init__(self, root: Path):
        self.root = root / "objects"

    def path(self, h):
        return self.root / h[:2] / h

    def put(self, data: bytes, h=None) -> str:
        h = h or sha(data)
        p = self.path(h)
        if not p.exists():
            p.parent.mkdir(parents=True, exist_ok=True)
            tmp = p.with_name(p.name + f".{os.getpid()}.tmp")
            tmp.write_bytes(zlib.compress(data, 1))
            os.replace(tmp, p)
        return h

    def get(self, h) -> bytes:
        return zlib.decompress(self.path(h).read_bytes())

    def gc(self, keep):
        if not self.root.exists():
            return 0
        removed = 0
        for d in self.root.iterdir():
            for p in d.iterdir():
                if p.name not in keep:
                    p.unlink()
                    removed += 1
        return removed


def hash_tree(folder: Path):
    """{posix relative path: sha256} for every file under folder."""
    out = {}
    for root, _, files in os.walk(folder):
        for f in files:
            p = Path(root) / f
            out[p.relative_to(folder).as_posix()] = sha(p.read_bytes())
    return out


class Disk:
    """The stage folder on disk, kept in step with a {path: sha} map."""

    def __init__(self, stage: Path, store: Store):
        self.stage, self.store = stage, store
        self.disk, self.stat = {}, {}

    def scan(self, keep_new=True):
        out = {}
        for root, dirs, files in os.walk(self.stage):
            dirs.sort()
            for f in files:
                p = Path(root) / f
                rel = p.relative_to(self.stage).as_posix()
                st = p.stat()
                key = (st.st_size, st.st_mtime_ns)
                if rel in self.disk and self.stat.get(rel) == key:
                    out[rel] = self.disk[rel]
                    continue
                data = p.read_bytes()
                out[rel] = self.store.put(data) if keep_new else sha(data)
                self.stat[rel] = key
        self.disk = dict(out)
        return out

    def materialize(self, target):
        for rel in [r for r in self.disk if r not in target]:
            (self.stage / rel).unlink()
            del self.disk[rel]
        for rel, h in target.items():
            if self.disk.get(rel) == h:
                continue
            p = self.stage / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(self.store.get(h))
            st = p.stat()
            self.disk[rel], self.stat[rel] = h, (st.st_size, st.st_mtime_ns)


def external_sig(path: str, cache={}):
    p = Path(path)
    try:
        if p.is_dir():
            return "dir:" + sha("\n".join(sorted(os.listdir(p))).encode())
        st = p.stat()
    except OSError:
        return None
    key = (path, st.st_size, st.st_mtime_ns)
    if key not in cache:
        cache[key] = sha(p.read_bytes())
    return cache[key]


def owner(rel: str, keys):
    """Clip key whose own file this is (data/<key>.json|.wgm, human_v5/<key>.bin), else None."""
    folder, _, name = rel.rpartition("/")
    if folder not in ("data", "human_v5"):
        return None
    stem = name.split(".", 1)[0]
    return stem if stem in keys else None


def listing(tree, rel_dir):
    prefix = rel_dir + "/" if rel_dir else ""
    return sorted({p[len(prefix):].split("/", 1)[0] for p in tree if p.startswith(prefix)})


def keyed(item, keys):
    return (isinstance(item, str) and item in keys) or (isinstance(item, dict) and item.get("id") in keys)


def mask(o, keys):
    if isinstance(o, dict):
        return {k: mask(v, keys) for k, v in o.items() if k not in keys}
    if isinstance(o, list):
        return [mask(v, keys) for v in o if not keyed(v, keys)]
    return o


class NoMerge(Exception):
    pass


def merge(rec, before, now, keys):
    """The recorded step output `rec` with the dirty clips' entries of `now` carried over.
    `before` is the recorded step input. Raises NoMerge when that is not well defined."""
    if rec == before:
        return now
    if isinstance(rec, dict) and isinstance(before, dict) and isinstance(now, dict):
        out = {}
        for k, v in rec.items():
            if k in keys:
                if before.get(k, NoMerge) != v:
                    raise NoMerge(k)  # the step changed a dirty entry itself
                if k in now:
                    out[k] = now[k]
            elif k in before and k in now:
                out[k] = merge(v, before[k], now[k], keys)
            elif mask(v, keys) == v:
                out[k] = v
            else:
                raise NoMerge(k)
        if any(k in keys and k not in rec for k in now):
            raise NoMerge("new dirty key")
        return out
    if isinstance(rec, list) and isinstance(before, list) and isinstance(now, list):
        kr = [v for v in rec if keyed(v, keys)]
        kb = [v for v in before if keyed(v, keys)]
        kn = [v for v in now if keyed(v, keys)]
        if not (kr or kb or kn):
            return rec
        if [i for i, v in enumerate(rec) if keyed(v, keys)] != [i for i, v in enumerate(now) if keyed(v, keys)] \
                or kr != kb or len(rec) != len(now):
            raise NoMerge("list")
        return [n if keyed(r, keys) else r for r, n in zip(rec, now)]
    if mask(rec, keys) == rec:
        return rec  # changed by the step itself and holds no dirty entries
    raise NoMerge("type")


def json_format(data: bytes):
    text = data.decode("utf8")
    obj = json.loads(text)
    for fmt in JSON_FORMATS:
        for tail in ("", "\n"):
            if json.dumps(obj, **fmt) + tail == text:
                return obj, fmt, tail
    raise NoMerge("unknown json layout")


class Runner:
    """Stands in for `subprocess` in the pipeline: `run(cmd, check=True)` runs or replays one step."""

    def __init__(self, stage: Path, repo: Path, store: Store, disk: Disk, tree, keys, old_steps=None,
                 old_stage0=None, dirty=()):
        self.stage, self.repo, self.store, self.disk = stage.resolve(), repo, store, disk
        self.T = dict(tree)
        self.keys = set(keys)
        self.S = dict(old_stage0) if old_stage0 is not None else None
        self.old = old_steps
        self.dirty = set(dirty)
        self.steps = []
        self.real = self.replayed = 0
        self.real_seconds = 0.0
        self.site = Path(tempfile.mkdtemp(prefix="app3d_trace_"))
        (self.site / "sitecustomize.py").write_text(SITE)
        self.skip = SKIP_PREFIXES + (str(self.site),)
        self.notes = []

    def argv(self, cmd):
        out = []
        for c in cmd[1:]:
            c = str(c)
            if c.startswith(str(self.stage)):
                c = "<stage>" + c[len(str(self.stage)):]
            elif c.startswith(str(self.repo)):
                c = "<repo>" + c[len(str(self.repo)):]
            out.append(c)
        return out

    def env(self, trace=None):
        env = dict(os.environ, PYTHONHASHSEED="0")
        env["PYTHONPATH"] = os.pathsep.join([str(self.site)] + [p for p in [os.environ.get("PYTHONPATH")] if p])
        if trace:
            env["APP3D_TRACE"] = str(trace)
        return env

    def traced(self, cmd, check=True, before=None):
        """Run cmd with the trace hook; return the reads it made."""
        trace = self.site / f"trace_{len(self.steps)}_{time.time_ns()}.log"
        subprocess.run([str(c) for c in cmd], check=check, env=self.env(trace))
        files, dirs, ext = set(), set(), {}
        stage = str(self.stage) + os.sep
        lines = trace.read_text("utf8", "surrogateescape").splitlines() if trace.exists() else []
        for line in lines:
            kind, _, p = line.partition("\t")
            rp = os.path.realpath(p)
            if rp.startswith(stage) or rp == str(self.stage):
                rel = Path(rp).relative_to(self.stage).as_posix() if rp != str(self.stage) else ""
                if kind == "l" or os.path.isdir(rp):
                    dirs.add("" if rel == "." else rel)
                else:
                    files.add(rel)
            elif kind == "l":
                continue  # import machinery lists sys.path folders; a new file in tools/ must not count as a change
            elif "__pycache__" in rp or rp.endswith(".pyc") or "site-packages" in rp or rp.startswith(self.skip):
                continue
            else:
                ext[rp] = None
        return dict(files=sorted(files), dirs=sorted(dirs), ext=ext)

    def run(self, cmd, check=True):
        i = len(self.steps)
        argv = self.argv(cmd)
        rec = None
        if self.old is not None and self.S is not None:
            if i < len(self.old) and self.old[i]["argv"] == argv:
                rec = self.old[i]
            else:
                self.notes.append(f"step {i} {' '.join(argv[:1])}: step list changed, real runs from here")
                self.S = None
        self.why = "no record"
        if rec is not None:
            why = self.why = self.try_replay(rec)
            if why is None:
                self.replayed += 1
                self.steps.append(dict(rec, writes=self.last_writes))
                return subprocess.CompletedProcess(cmd, 0)
        return self.run_real(cmd, check, rec)

    def try_replay(self, rec):
        T, S, reads = self.T, self.S, rec["reads"]
        for p, h in reads["ext"].items():
            if external_sig(p) != h:
                return f"input changed: {p}"
        for d in reads["dirs"]:
            if listing(T, d) != listing(S, d):
                return f"folder listing changed: {d or '.'}"
        diff = [p for p in reads["files"] if T.get(p) != S.get(p)]
        for p in diff:
            if owner(p, self.keys) is not None or not p.endswith(".json") or p not in T or p not in S:
                return f"read {p}"
            if mask(json.loads(self.store.get(T[p])), self.dirty) != mask(json.loads(self.store.get(S[p])), self.dirty):
                return f"read {p} (beyond the changed clips)"
        newT = dict(T)
        writes = {}
        for p, h in rec["writes"].items():
            if h is None:
                newT.pop(p, None)
                writes[p] = None
            elif T.get(p) == S.get(p) or p not in reads["files"]:
                newT[p] = h
                writes[p] = h
            else:
                try:
                    obj, fmt, tail = json_format(self.store.get(h))
                    out = merge(obj, json.loads(self.store.get(S[p])), json.loads(self.store.get(T[p])), self.dirty)
                    data = (json.dumps(out, **fmt) + tail).encode("utf8")
                except (NoMerge, ValueError, KeyError) as e:
                    return f"cannot carry the changed clips through {p} ({e})"
                newT[p] = writes[p] = self.store.put(data)
        self.T = newT
        self.advance_S(rec)
        self.last_writes = writes
        return None

    def advance_S(self, rec):
        for p, h in rec["writes"].items():
            if h is None:
                self.S.pop(p, None)
            else:
                self.S[p] = h

    def run_real(self, cmd, check, rec):
        self.disk.materialize(self.T)
        t = time.time()
        reads = self.traced(cmd, check)
        dt = time.time() - t
        self.real += 1
        self.real_seconds += dt
        new = self.disk.scan()
        writes = {p: h for p, h in new.items() if self.T.get(p) != h}
        writes.update({p: None for p in self.T if p not in new})
        reads["ext"] = {p: external_sig(p) for p in reads["ext"]}
        self.T = new
        self.steps.append(dict(argv=self.argv(cmd), reads=reads, writes=writes, seconds=round(dt, 1)))
        if rec is not None and self.S is not None:
            self.advance_S(rec)
            for p in set(self.T) | set(self.S):
                k = owner(p, self.keys)
                if k and self.T.get(p) != self.S.get(p):
                    self.dirty.add(k)
        name = " ".join(a.rsplit("/", 1)[-1] for a in self.argv(cmd) if not a.startswith("<stage>"))
        if self.old is not None:
            print(f"[refresh] ran {name} ({dt:.0f} s): {self.why}", flush=True)
        return subprocess.CompletedProcess(cmd, 0)

    def finish(self):
        self.disk.materialize(self.T)
        shutil.rmtree(self.site, ignore_errors=True)


def clip_sigs(master: Path):
    """Per-clip master hash (motion + equipment + manifest entry) and the master's shared part."""
    manifest = json.loads((master / "human_v5/manifest.json").read_text())
    out = {}
    for c in manifest["clips"]:
        k = c["id"]
        h = hashlib.sha256()
        for p in (master / "data" / f"{k}.json", master / "human_v5" / f"{k}.bin"):
            h.update(p.read_bytes() if p.exists() else b"-")
        h.update(json.dumps(c, sort_keys=True).encode())
        out[k] = h.hexdigest()
    shared = {k: v for k, v in manifest.items() if k != "clips"}
    shared["clip_ids"] = [c["id"] for c in manifest["clips"]]
    return out, sha(json.dumps(shared, sort_keys=True).encode())


def load_record(root: Path):
    p = root / "record.json"
    if not p.exists():
        return None
    rec = json.loads(p.read_text())
    return rec if rec.get("version") == VERSION else None


def save_record(root: Path, store: Store, record):
    record["version"] = VERSION
    tmp = root / "record.json.tmp"
    tmp.write_text(json.dumps(record, ensure_ascii=False, separators=(",", ":")))
    os.replace(tmp, root / "record.json")
    keep = set(record["stage0"].values()) | set(record["final"].values())
    for step in record["steps"]:
        keep |= {h for h in step["writes"].values() if h}
    return store.gc(keep)
