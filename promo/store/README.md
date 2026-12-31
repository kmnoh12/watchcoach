# 구글플레이 소개 이미지 원본

HTML이 아니라 파이썬 스크립트와 Blender 모델이 원본이다. 글자, 색, 배치는 각 폴더의 `make.py`에서 고친다. 저장소 맨 위 폴더에서 실행한다.

| 시안 | 상태 (2026-12-29) | 다시 만들기 | 결과 |
|---|---|---|---|
| C, 아쿠아 단색 | 기준 시안, 더 다듬는 중 (확정 아님) | `python3 promo/store/C/make.py` (여덟 언어 쉰여섯 장, 맥과 윈도우 모두, 한 장만 빠르게: `--only 01_ko --draft`, 한 언어만: `--only _en`, 글자만: `--no-render`) | `C/out/` (한눈에: `sheet_C_<언어>.png`) |
| B, 어두운 배경과 눈금 | 보관. 출시 뒤 스토어 A/B 비교 후보 | `python3 promo/store/B/make.py B` (몇 초) | `B/out/` |

- `raw/`는 실제 앱 화면 캡처, `B/art/`는 B의 기기 렌더(다시 뽑기: `B/render_devices.py`, 명령은 `B/make.py` 맨 위), `C/render.py`는 C의 Blender 장면이다. `C/raw/capture_tests/`는 화면을 찍은 임시 코드.
- 기기 모델: `promo/models/galaxy_s25_ultra.blend`, `promo/models/galaxy_watch8.blend`(제작 `build_galaxy_watch8.py`). 글꼴: `promo/parts/fonts/`, B 제목은 맥 기본 글꼴이라 맥에서만 같다.
- 지금 있는 장(`_ko` `_en` `_de` `_es` `_ja` `_pt-BR` `_zh-Hans` `_zh-Hant`): 01 자동 횟수, 02 세트 기록, 03 3D 자세 안내, 04 휴식 타이머, 05 유산소, 06 통계, feature 대표 그림. 한국어 밖의 앱 이름은 모두 WatchCoach.
- 언어별 문구와 캡처는 `C/make.py`의 `LANG`에서 고친다. 대표 그림은 워치와 폰이 같은 운동, 같은 횟수인 캡처(`pair`)를 쓴다.
- 한국어·영어 밖 여섯 언어의 앱 화면은 `bash promo/store/C/capture.sh`(윈도우)로 다시 찍는다. 시험 코드를 잠깐 넣었다가 지우고, 통계의 빈 인체 칸은 `C/fill_body.py`가 앱 뷰어 그림으로 채운다. 화면 배치가 바뀌면 `more()`의 세트 표와 그래프 높이도 맞춘다.
- 스토어의 Wear OS 화면은 `C/out/wear_01~03_<언어>.png` 세 장(정사각형, 기기 테두리 없음). `C/raw/wear/`의 캡처에서 투명 정보만 뺀 것. 일본어·중국어 제목 글꼴 Noto Sans CJK는 앱 테스트가 받아 둔 묶음에서 꺼내 쓴다.
- `C/raw/3d/lat_pull_down_*.png`는 앱에 들어 있는 3D 뷰어에서 랫풀다운의 진행도 0, 0.5, 1을 찍은 것(뷰어 주소에 `?ex=lat_pull_down&snap=0&muscles=1`, `__snap(진행도)`).
- C의 장마다 한 가지 발상: 1장은 막대 열 개 중 센 일곱 개만 검정(화면의 7/10회), 세트 기록은 세트 표 전체가 폰에서 떠오름, 자세 안내는 폰의 3D 카드 아래로 한 동작이 시작·중간·끝 세 장으로 펼쳐짐, 휴식은 남은 시간만큼 남은 원판(화면의 70초/90초), 유산소는 워치를 감싸는 운동장 트랙, 통계는 그래프의 두 선이 화면에서 굵은 줄로 솟음(선 모양은 캡처에서 그대로 읽는다). 앱 화면을 바꾸면 막대 수와 원판 비율도 `C/make.py`에서 같이 맞춘다.
- 문구: 요로 끝내지 않고 끝에 마침표를 쓰지 않는다. 짧은 명사 위주. 앱 기능이 주인공이고 3D 인물은 작게.
