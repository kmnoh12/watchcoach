# 워치코치 (3D 설계 · 앱 빌드·배포 통합 저장소)

## 이 폴더 하나에서 전부 한다 (브랜치 `main`)
- 예전에 나뉘어 있던 3D 설계 작업장(`design/`)과 폰·워치 앱 빌드·배포(`core/`, `phone/`, `wear/`, `updates/`, `tools/`)를 이 `워치코치` 폴더 하나로 합쳤다.
- 다만 3D 설계물(`design/`)이나 PC 뷰어에서 고친 결과가 **저절로 폰 앱에 들어가지는 않는다.** 아래 절차로 앱 묶음(`phone/src/main/assets/viewer3d/`)에 반영해야 폰에 들어간다.

## 3D 모델/동작을 고친 뒤 폰에 반영하는 법
폰의 3D는 V5 사람 모델(새 손, 정점 1,401개)과 왼손목 워치이고, `phone/src/main/assets/viewer3d/`에 압축(WGP2, 손실 없음)된 묶음으로 들어 있다. PC 카탈로그와 클립 도구는 아직 옛 손(정점 893개) 기준이라, **옛 손 원본 묶음(`work/viewer3d-oldhand/`)을 고친 뒤 마지막에 새 손으로 변환**한다. 두 폴더 모두 git에 없고 도구로 다시 만든다.
1. PC에서 고친 결과는 `~/Library/Application Support/__PROTECTED_WATCHCOACH_VIEWER__/v5-catalog/`에 게시된다. 확인 주소: `http://127.0.0.1:8765/v5-catalog/?human=v5-guide&front=moderate&clip=<운동id>`
2. 고친 운동 몇 개만 옛 손 원본 묶음에 반영: `python3 tools/update_app3d_v5_clips.py --update <운동id> ...` (앱에서 빠진 운동은 `--remove <id>`). 기본 대상이 `work/viewer3d-oldhand`다. 새 손 묶음(폰 폴더)에 직접 돌리면 삼각형 검사에서 멈추는 게 정상이다.
3. 전체를 처음부터 다시 만들 때만: `python3 tools/build_app3d_v5.py --extra design/exercise-figure/lowpoly-remake/gemini_job/v5_arm_rebuild/app_rollout_20261109/rolling_trial --output work/viewer3d-oldhand`
4. **항상 마지막에** 새 손 변환: `python3 tools/refresh_app3d_newhand.py` (Blender 5.2, numpy, scipy 필요, 맥 약 3분). 원본 묶음 247개를 새 손으로 바꾸고 손가락을 손잡이에 맞춘 뒤 워치(`tools/viewer3d/watch_v5.json`)를 넣어 폰 폴더를 교체한다. 손가락이 손잡이를 1mm 넘게 파고드는 운동이 있으면 WARNING을 띄우니, 그 운동은 카탈로그에서 동작을 고친다. 손잡이가 손바닥에 살짝 박힌 경우만 손잡이를 최대 8mm 비키고, 결과는 `hand_fit_report.json`에 남는다.
   - **기본은 바뀐 것만 다시 한다.** 그냥 실행하면 원본 묶음에서 바뀐 클립만 새 손으로 다시 바꾸고, 파이프라인 단계마다 읽는 파일이 지난번과 똑같으면 기록(`work/viewer3d-refresh-record`)에서 결과를 그대로 꺼내 쓰고 달라진 단계만 실제로 돌린다. 결과는 전체 재생성과 바이트까지 같다(`tools/check_app3d_incremental.py`로 증명). 특정 운동만: `--only hammer_curl alternating_hammer_curl` (운동id나 클립 키). 처음부터 전부: `--full`. 기록이 없거나, 폰 폴더가 기록과 다르거나, 손·리그·기본 몸·변환 코드가 바뀌면 알아서 전체로 돈다(`--only`일 때는 경고만 하고 그 운동만 바꾼다).
   - 워커(Neon 등)는 운동 몇 개를 고쳤으면 `--full` 말고 `--only <운동id>`나 그냥 실행을 쓴다. refresh 잠금(`work/app_machine_plan/rollout_chain/locks/refresh`) 규칙은 그대로다.
5. `work/viewer3d-oldhand`가 없는 PC에서는 3번(전체 재생성)부터 한다. `tools/sync_v5_to_app.sh`도 3번→4번 순서로 돈다.
6. 반영 확인 후 앱을 빌드한다. 4번까지가 "내 폰에 반영"이고, 폰 배포(`tools/release.sh`)는 사용자가 말할 때만 한다.
- **최신 폰 번들 다중 운동 웹뷰어(기본 확인용)**: `python3 tools/serve_phone_viewer.py --daemon` 실행 후 `http://127.0.0.1:8766/` (또는 `?ex=<운동id>`). `phone/src/main/assets/viewer3d/`를 실시간(no-store)으로 읽어 251개 운동을 한글·ID 검색/부위 필터로 전환하며 볼 수 있다. 사용자가 웹뷰어를 요청하면 구버전 `8765/v5-catalog`나 단건 링크 대신 이 주소를 띄워준다.
- **기본 인체 모델은 V6**(`promo/models/v6.blend`): V5 몸 + 새 손 + 왼손목 워치(실제 크기 44.8mm), 앱 뷰어와 릴스 주인공 모두 앱 아쿠아(#63d6de). 폰 묶음 폴더·도구 이름에 남은 `v5`는 내부 이름일 뿐이다.
- 새 손 모델 자체를 다시 만들 때: `promo/models/fix_v5_hands.py`(옛 손 blend에만 적용), V6 워치 착용 모델은 `promo/models/build_v5_with_watch.py -- --no-render`(→ `v6.blend`), 폰 워치 파일은 `python3 tools/build_v5_watch_asset.py`. 릴스 소스 .blend의 주인공 교체는 `promo/tools/swap_hero_v6.py`.
- 통계 탭 인체(`tools/viewer3d/human_stats.html`)는 근육 면을 번호가 아니라 위치(면 중심 좌표)로 저장한다. 손·워치를 바꿔 면 번호가 섞여도 안 깨진다. 4번과 `tools/release.sh`가 `tools/check_stats_faces.py`로 검사해서 몸통이 바뀌어 면을 못 찾으면 멈추고, 페이지도 빨간 글씨로 불일치를 띄운다. 몸통 자체를 다시 만들면 근육 면을 새로 골라야 한다.
- 폰 뷰어는 기구 움직임을 사람과 같은 시간축(`acts`)으로 재생한다. 사람 프레임마다 저장한 기구는 그 시각에 맞고, 다른 개수로 저장한 기구만 균등 간격으로 재생한다.
- 운동을 앱 목록에서 빼면: `WorkoutData.kt`(목록) + `WorkoutDataTest.kt`(개수) + `tools/viewer3d/camera_views.json` + `phone/src/main/assets/previews/<id>.webp` + 위 `--remove`.
- 구도 `tools/gen_camera_views.py`, 썸네일 촬영 `tools/preview_capture.py`.

## 새 소품·가구·기구 제작 분업 (Forma → Blender)
- 릴스 배경 소품·가구·가전이나 앱 뷰어용 기구 부품처럼 **각지고 딱딱한 하드서페이스 모델**을 새로 만들거나 치수를 고칠 때는 블렌더 파이썬(`bpy`)으로 맨땅에서 깎지 않는다.
- **1단계(Forma)**: `forma-props` 스킬대로 `forma-3d`(`PATH="$HOME/.local/bin:$PATH" forma-3d eval --scene --strict --critique --out <이름>.glb --render <이름>.png`)로 원형·치수·기본 색을 빠르게 뽑고, 4면 프리뷰 PNG를 눈으로 검수해 형태를 확정한다. (임시·보조 도형 변수는 반드시 `_` 접두어 사용.)
- **2단계(Blender)**: 확정된 `.glb`를 블렌더로 불러와 **배치·재질/질감·한글 안내문/화면 텍스처·간단한 잔디테일(스티커, 전선 등) 마무리**만 맡긴다.
- **금지/경계**: CAD 불리언으로 만든 메시를 블렌더에서 크게 뜯어고치거나 변형하지 않는다(모양·치수 수정은 `.forma` 스크립트를 고쳐 `.glb` 재출력). 반대로 **인간·캐릭터·조연 메시, 천·수건·가방·쿠션 같은 부드러운 물체, 에어팟 맥스·운동화처럼 매끈한 곡면·인체공학 디테일이 핵심인 히어로 소품**은 Forma를 거치지 않고 처음부터 블렌더로 만든다. 리깅·모션·최종 EEVEE 렌더도 기존대로 블렌더 전용이다.

## 작업 시작 전 GitHub 최신화
- 워치코치 작업이나 확인(최신 버전 조회, 렌더, 코드·씬 수정 등)을 시작하기 전에 먼저 `git fetch origin main`으로 원격 상태를 확인한다.
- 로컬 `main`이 `origin/main`보다 뒤처져 있고 워킹 트리가 깨끗하면 `git pull --ff-only origin main`으로 최신본을 먼저 내려받은 뒤 진행한다.
- 로컬에 미커밋 변경이 있거나 fast-forward가 안 되면 강제로 덮어쓰지 말고 상태를 먼저 알린다. 오프라인이면 로컬 기준임을 알리고 진행한다.

## 변경 완료와 GitHub 반영
- 워치코치 수정 요청(앱 코드, Blender 씬·모델, 생성 코드·에셋 등)은 결과를 확인한 뒤 해당 요청의 변경만 커밋하고 GitHub의 `main`에 푸시한다. 원격 반영을 확인하고 커밋 링크를 보고한다. 사용자가 로컬 작업만 요청하면 푸시를 생략한다.

## 하지 말 것
- 사용자가 말하기 전에 배포하지 않는다. 다른 작업(결과 화면 등)의 미커밋 변경을 같이 커밋하지 않는다.
- 씬 디테일 스크립트가 기존 오브젝트를 교체할 때 옛 원본을 숨겨 두지 않는다. 지운다(용량 낭비, 시뮬레이터 내보내기에 딸려 나옴). 남은 숨긴 원본 정리는 `promo/tools/cleanup_hidden_originals.py`.
