#!/usr/bin/env python3
"""바꾼 파일과 직접 관련된 테스트만 고른다. 전체 테스트는 없다. 규칙: CLAUDE.md '검사 규칙'.
  python3 tools/check_changed.py          고르고 실행
  python3 tools/check_changed.py --list   고르기만
  python3 tools/check_changed.py --base <커밋>   비교 기준(기본 origin/main)
"""
import hashlib, os, subprocess, sys, time
from pathlib import Path

WINDOWS = os.name == "nt"
if WINDOWS:
    sys.stdout.reconfigure(encoding="utf-8")
LIMIT = 15
# 측정 엔진 버전을 적어 둔 테스트. 0.2.57 배포를 막은 옛 기대값이 모두 여기 있었다.
ENGINE = ("ExerciseTrackingProfiles", "DetectorCompatibility", "ProfiledMotionRepDetector")
ENGINE_TESTS = ("ExerciseTrackingProfileTest", "CycleAxisRepDetectorTest", "DetectorCompatibilityTest",
                "PhoneDetectorSupportTest", "CurlCaptureTest", "PatternActiveServiceTest")
# 폰 화면 코드를 바꾸면 앱이 켜지는지 항상 본다. 0.2.65는 이 시험이 안 뽑혀서 켜지자마자 꺼지는 채로 배포됐다.
LAUNCH_TEST = "MainTabRestorationTest"
TASK = {"core": ":core:test", "phone": ":phone:testDebugUnitTest", "wear": ":wear:testDebugUnitTest",
        "updates": ":updates:testDebugUnitTest"}
COMPILE = {"core": ":core:compileKotlin", "phone": ":phone:compileDebugKotlin", "wear": ":wear:compileDebugKotlin",
           "updates": ":updates:compileDebugKotlin"}


def git(*a):
    return subprocess.run(["git", "-c", "core.quotepath=off", *a], capture_output=True, encoding="utf-8", check=True).stdout


os.chdir(git("rev-parse", "--show-toplevel").strip())
base = sys.argv[sys.argv.index("--base") + 1] if "--base" in sys.argv else "origin/main"
start = git("merge-base", base, "HEAD").strip()
changed = set(git("diff", "--name-only", start).splitlines())
changed |= set(git("ls-files", "--others", "--exclude-standard", "--", *TASK).splitlines())
code = sorted(f for f in changed if f.split("/")[0] in TASK and f.endswith(".kt") and Path(f).exists())
tests = {p.stem: p for m in TASK for p in Path(m, "src/test").rglob("*Test.kt")}

names = {Path(f).stem for f in code if "/src/main/" in f}
own = [Path(f).stem for f in code if Path(f).stem in tests]                 # 이번에 고친 테스트
engine = [t for t in ENGINE_TESTS if t in tests] if names & set(ENGINE) else []
near = sorted(t for t in tests if any(t.startswith(n) for n in names))      # 이름이 같은 테스트
launch = [LAUNCH_TEST] if any(f.startswith("phone/src/main/") for f in code) else []
picked = list(dict.fromkeys(launch + engine + own + near))
if len(picked) > LIMIT:
    print(f"관련 테스트 {len(picked)}개 중 {LIMIT}개만. 뺀 것: {', '.join(picked[LIMIT:])}")
    picked = picked[:LIMIT]

args = []
for t in picked:
    p = tests[t]
    compose = p.parts[0] == "phone" and ("ui" in p.parts or t.startswith("CalibrationCameraActivityTest"))
    args.append((":phone:testDebugCompose" if compose else TASK[p.parts[0]], t))
cmd = []
for task in dict.fromkeys(a[0] for a in args):
    cmd.append(task)
    for t in (t for k, t in args if k == task):
        cmd += ["--tests", f"*.{t}"]
# 테스트가 없는 모듈은 컴파일만 확인
cmd += [COMPILE[m] for m in sorted({f.split("/")[0] for f in code} - {tests[t].parts[0] for t in picked})]
print("고른 테스트:", ", ".join(picked) or "없음", flush=True)
if not cmd:
    print("앱 코드 변경 없음. 돌릴 검사 없음.")
    sys.exit(0)
if "--list" in sys.argv:
    print(" ".join(cmd))
    sys.exit(0)

# 같은 내용이 이미 통과했으면 다시 안 돌린다(워커가 돌린 것을 총괄이 또 돌리는 일 방지).
store = Path(git("rev-parse", "--path-format=absolute", "--git-common-dir").strip()) / "watchcoach-check"
store.mkdir(exist_ok=True)
h = hashlib.sha256(" ".join(cmd).encode())
for f in sorted(set(code) | {tests[t].as_posix() for t in picked}):
    h.update(f.encode() + Path(f).read_bytes())
stamp = store / h.hexdigest()
if stamp.exists():
    print("같은 내용이 이미 통과했어. 건너뜀.")
    sys.exit(0)
projects = Path.home() / "Documents/Default Project"
if WINDOWS:
    kit = projects / "android-build-tools"
    java, sdk = kit / "jdk17", Path(os.environ["LOCALAPPDATA"], "Android/Sdk")
    gradle = kit / "gradle-8.11.1/bin/gradle.bat"
else:
    kit = projects / "안드로이드-에뮬레이터"
    java, sdk = kit / "jdk17/Contents/Home", kit / "android-sdk"
    gradle = kit / "gradle-8.11.1/bin/gradle"
missing = [str(p) for p in (java, sdk, gradle) if not p.exists()]
if missing:
    sys.exit("빌드 도구가 없어서 검사를 못 했어: " + ", ".join(missing))
env = {**os.environ, "JAVA_HOME": str(java), "ANDROID_HOME": str(sdk), "ANDROID_SDK_ROOT": str(sdk)}


def wait_lock(f):
    """한 번에 하나만 돌린다(8GB 맥). 앞의 검사가 끝날 때까지 기다린다."""
    if not WINDOWS:
        import fcntl
        fcntl.flock(f, fcntl.LOCK_EX)
        return
    import msvcrt
    while True:
        try:
            msvcrt.locking(f.fileno(), msvcrt.LK_NBLCK, 1)
            return
        except OSError:
            time.sleep(1)


with open(store / "lock", "w") as lock:
    wait_lock(lock)
    run = [str(gradle), "--max-workers=3", "-q", *cmd]
    first = subprocess.run([run[0], "--offline", *run[1:]], env=env, stderr=subprocess.PIPE)
    code_ = first.returncode
    if code_ and b"No cached version" in first.stderr:
        print("빌드 부품이 빠져 있어서 공식 저장소(Google·Maven)에서 받아 다시 실행", flush=True)
        code_ = subprocess.run(run, env=env).returncode
    else:
        sys.stderr.buffer.write(first.stderr)
if code_ == 0:
    stamp.touch()
    print("통과")
sys.exit(code_)
