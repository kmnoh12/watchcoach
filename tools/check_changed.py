#!/usr/bin/env python3
"""바꾼 파일과 직접 관련된 테스트만 고른다. 전체 테스트는 없다. 규칙: CLAUDE.md '검사 규칙'.
  python3 tools/check_changed.py          고르고 실행
  python3 tools/check_changed.py --list   고르기만
  python3 tools/check_changed.py --base <커밋>   비교 기준(기본 origin/main)
"""
import fcntl, hashlib, os, subprocess, sys
from pathlib import Path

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
    return subprocess.run(["git", "-c", "core.quotepath=off", *a], capture_output=True, text=True, check=True).stdout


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
print("고른 테스트:", ", ".join(picked) or "없음")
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
for f in sorted(set(code) | {str(tests[t]) for t in picked}):
    h.update(f.encode() + Path(f).read_bytes())
stamp = store / h.hexdigest()
if stamp.exists():
    print("같은 내용이 이미 통과했어. 건너뜀.")
    sys.exit(0)
kit = Path.home() / "Documents/Default Project/안드로이드-에뮬레이터"
env = {**os.environ, "JAVA_HOME": str(kit / "jdk17/Contents/Home"), "ANDROID_HOME": str(kit / "android-sdk"),
       "ANDROID_SDK_ROOT": str(kit / "android-sdk")}
with open(store / "lock", "w") as lock:   # 8GB 맥: 한 번에 하나
    fcntl.flock(lock, fcntl.LOCK_EX)
    code_ = subprocess.run([str(kit / "gradle-8.11.1/bin/gradle"), "--offline", "--max-workers=3", "-q", *cmd], env=env).returncode
if code_ == 0:
    stamp.touch()
    print("통과")
sys.exit(code_)
