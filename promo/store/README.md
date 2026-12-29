# 구글플레이 소개 이미지 원본

HTML이 아니라 파이썬 스크립트와 Blender 모델이 원본이다. 글자, 색, 배치는 각 폴더의 `make.py`에서 고친다. 저장소 맨 위 폴더에서 실행한다.

| 시안 | 상태 (2026-12-29) | 다시 만들기 | 결과 |
|---|---|---|---|
| C, 아쿠아 단색 | 기준 시안, 더 다듬는 중 (확정 아님) | `python3 promo/store/C/make.py` (약 3분, 한 장만 빠르게: `--only 01 --draft`, 글자만: `--no-render`) | `C/out/` |
| B, 어두운 배경과 눈금 | 보관. 출시 뒤 스토어 A/B 비교 후보 | `python3 promo/store/B/make.py B` (몇 초) | `B/out/` |

- `raw/`는 실제 앱 화면 캡처, `B/art/`는 B의 기기 렌더(다시 뽑기: `B/render_devices.py`, 명령은 `B/make.py` 맨 위), `C/render.py`는 C의 Blender 장면이다. `C/raw/capture_tests/`는 화면을 찍은 임시 코드.
- 기기 모델: `promo/models/galaxy_s25_ultra.blend`, `promo/models/galaxy_watch8.blend`(제작 `build_galaxy_watch8.py`). 글꼴: `promo/parts/fonts/`, B 제목은 맥 기본 글꼴이라 맥에서만 같다.
- 지금 있는 장: 자동 횟수, 세트 기록, 휴식 타이머, 대표 그림(한국어). 없는 장: 자세 안내, 유산소, 통계, 영어판.
- C의 장마다 한 가지 발상: 1장은 막대 열 개 중 센 일곱 개만 검정(화면의 7/10회), 세트 기록은 세트 표 전체가 폰에서 떠오름, 휴식은 남은 시간만큼 남은 원판(화면의 70초/90초). 앱 화면을 바꾸면 막대 수와 원판 비율도 `C/make.py`에서 같이 맞춘다.
- 문구: 요로 끝내지 않고 끝에 마침표를 쓰지 않는다. 짧은 명사 위주. 앱 기능이 주인공이고 3D 인물은 작게.
