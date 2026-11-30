# S3 기구 레퍼런스 조사 체크포인트

2026-12-01 · 조사 기준 커밋 `ed22df51f297ad8b8d4818976b141354065cea69`

**최종 상태: 5개 배치, 71/71 완료.** [기종별 기준표](REFERENCES.md) · [우선순위별 차이](DEVIATIONS.md). 아래의 사용 한도와 재개 지침은 이전 실행 기록이며, 남은 조사 배치는 없다.

## 이전 실행 기록 (재개 전)

- 첫 실행에서 지정된 네이티브 `gpt-6.2-astra` 사진·형상 판정 5개 배치가 모두 사용 한도 오류로 종료됐다. 재시도 시각은 `Dec 6th, 2026 12:26 AM`으로 표시됐다.
- 2026-12-01 02:01 KST 재개 확인에서도 같은 정확한 모델로 배치 1~5를 모두 요청했다. 5개 모두 사용 한도로 종료됐고 저장된 배치 결과는 0건이다. 이번 오류가 표시한 재시도 시각은 2026-12-01 06:58 KST다. 같은 시점의 Codex 429 응답에도 같은 재설정 시각이 있었다.
- `REFERENCES.md`와 `DEVIATIONS.md`는 미작성 상태다. 조사 커밋과 푸시는 수행하지 않았다.

## 확정 범위

`WorkoutData.kt`의 현행 목록에서 장비 종류가 `머신`인 운동 ID 71개를 추출했다. `camera_views.json`과 앱의 `exercise_models.json`에 모두 매핑이 있다. 동일 기구를 쓰는 한 팔·그립·자세 변형도 운동별 한 행으로 잡았다. 스미스와 하이퍼익스텐션을 포함하며, 앱에서 별도로 `케이블`로 분류한 운동과 프리웨이트는 범위 밖이다.

`REFERENCES.md` 열은 운동 ID/이름, 단일 브랜드·모델, 프레임 구조, 사용자의 좌우·앞뒤 기준 스택 위치 및 핀 면, 패드·손잡이 형상, 작동 암의 원판 봉 위치, 동일 모델 제품·사진 링크, `PIN_FACING_FINAL.md`와의 대조로 구성한다. 원판 보관 봉은 작동 암의 원판 봉과 구분한다. `DEVIATIONS.md`에는 실물과 현행 3D의 확인된 차이를 우선순위와 증거를 붙여 적는다.

## 현재 앱 데이터에서 확인한 핀 배치

`phone/src/main/assets/viewer3d/data/wgm_manifest.json`의 `machineOverlays` 안에 있는 `kitTowers`의 축과 창 방향을 시작 자세의 골반과 양쪽 위팔 위치에 대조했다. 아래는 기존 `PIN_FACING_FINAL.md` 기록과 앱 묶음의 대조다. 새 실물 사진과의 독립 검증은 남아 있다. 앞으로 기울거나 몸을 튼 동작의 좌우는 패드와 프레임을 함께 보고 확정한다.

| 운동 | 현행 앱과 기존 기록의 대조 |
|---|---|
| 양팔·원암 핀식 시티드 로우 | 선택면이 좌석을 향하도록 이미 반영됐다. 양팔은 정면 중앙에 가깝고, 원암은 시작 자세 기준 앞·왼쪽에 있다. 원암의 프레임 기준 중앙 여부는 별도 확인이 필요하다. |
| 머신 리버스 플라이 2종 | 선택면이 사용자 오른쪽을 향하도록 이미 반영됐다. |
| 핀식 체스트 프레스, 프리처 컬, 핀식 숄더 프레스, 머신 딥스, 수평 레그프레스 | 오른쪽 타워와 사용자 쪽 선택면이 앱 데이터에 있다. 기존 기록의 회전 요청이 반영됐다. |
| 레그 익스텐션, 머신 글루트 킥백 | 앱은 왼쪽, 기존 실물 기록은 오른쪽이다. 앱 선택면은 사용자 쪽으로 이미 돌렸다. |
| 핀식 머신 풀다운 및 핀식 프론트 풀다운 | 앱은 오른쪽, 기존 실물 기록은 왼쪽이다. 앱 선택면은 사용자 쪽으로 이미 돌렸다. |
| 원암 핀식 머신 풀다운 | 앱에는 오른쪽 스택 1개, 기존 실물 기록에는 좌우 스택 2개가 있다. 실물의 핀 면은 잠정 기록이다. |
| 힙 어덕션·어브덕션 | 앱의 스택은 우측 전방에 있고, 기존 실물 기록은 앞 중앙이다. 앱은 선택면을 사용자 쪽으로 돌렸다. |
| 시티드 레그 컬 | 앱은 왼쪽, 기존 기록은 오른쪽이다. 기존 기록에서 실물의 핀이 가려져 있어 면 방향을 보류했다. |
| 라잉 레그 컬 | 앱은 왼쪽에서 몸의 머리 방향으로 열리는 배치다. 기존 기록은 왼쪽 스택에 좌석 쪽 선택면을 잠정 제시했다. |
| 머신 트라이셉스 익스텐션 | 앱 스택은 골반 기준 뒤쪽으로 크게 물러나 있다. 기존 실물 기록의 오른쪽 옆 배치와 같은지 제품의 평면도와 재대조할 항목이다. |
| 어시스티드 딥스, 토르소 로테이션 | 앱의 타워가 각각 좌측 전방, 좌측 후방으로 치우쳐 있다. 기존 기록에서 중앙 쪽을 제시했으나 핀 면은 잠정이다. |
| 랫풀다운 그립 변형 | 일부 변형에는 `kitTowers` 메타데이터가 없다. 기존 기록의 사용자 오른쪽 선택면은 신뢰도 낮음이다. 현행 파츠와 같은 모델의 핀이 보이는 사진을 함께 확인할 항목이다. |

## 재개 시 추가로 확보한 근거

- 앱 3D 비교 기준은 위 커밋 시점의 로컬 폰 뷰어 묶음이다. 해당 묶음은 Git 추적 대상에서 제외되어 있다. 확인한 `wgm_manifest.json`의 SHA-256은 `70930e22ba9361df1e481ddf20c615f3689d737b59c18ce8826532b69e8a3964`다.
- `leg_press_horizontal`의 앱 애니메이션은 좌판 및 등받이를 고정하고 발판을 수평으로 205 mm 움직인다. 실물의 가동부는 Matrix GO-S70 자체의 동작 자료를 보고 판정하면 된다. [Matrix 제품 자료](https://images.jhtassets.com/a5dbe697c16a028d96225ed38a2e3b692fdfaaa4/original/named/GoSeriesLegPress%2B75772%2Beng%2Bcz%2BProductSellSheetlargeprint.pdf) · [Matrix France의 동일 모델 영상](https://www.youtube.com/watch?v=cbcCekVD-Uo)
- `single_arm_machine_pulldown_pin`의 원암 기준 기종인 MTSFP는 공식 사양에서 독립 스택 2개를 명시한다. 현재 앱의 오른쪽 단일 스택과 차이가 확인된다. 각 핀의 방향은 사진 판정이 남아 있다. [Hammer Strength MTSFP 제품 페이지](https://www.lifefitness.com/en-us/catalog/strength-training/selectorized/hammer-strength-mts-iso-lateral-front-pulldown)
- 기본·언더·뉴트럴·맥·비하인드넥 랫풀다운의 앱 JSON에서 선택핀은 모두 전후 축으로 스택 중심을 관통한다. 이 파츠의 중심 좌표만으로 화면에 보이는 핀 머리의 방향을 확정할 수 없다. 번호열과 핀 머리를 실제로 그리는 오버레이까지 확인한다. 실물 비교 모델 코드는 HS-PD다. [Hammer Select 공식 매뉴얼](https://support.lifefitness.com/hc/en-us/articles/30288253394327-Hammer-Strength-Hammer-Select-Owner-s-Manual)

## 이전 재개 지침 (아래 단독 조사 기록이 최신)

1. 워치코치 저장소를 최신화하고 앱 목록·3D 묶음에 후속 변경이 있는지 확인한다. 기존 비교 자료는 `work/equipment_refs_20261129/<운동ID>/`의 사진, `sources.json`, `picks.md`, `motion_compare.md`와 `work/equipment_fix_20261129/PIN_FACING_FINAL.md`다. `pin_facing/model_sheets/`는 이전 캡처이므로 현행 묶음과 비교한 뒤 인용한다.
2. 아래 배치를 지정된 네이티브 Astra로 재개한다. 같은 기종의 실물 사진·제품 페이지에 근거해 형상을 채우고, 핀 면이 가린 경우 보류한다. 기존 표에 핀 판정이 없는 기구는 해당 여부를 표시한다.
3. 레퍼런스 표에 아래 71개 ID가 한 번씩 나오는지, 차이 목록의 각 항목에 해당 운동 ID와 근거가 있는지, 링크가 선택 기종과 일치하는지 검사한다. S3에 지정된 Git 잠금을 잡고 최신 `main`을 빠른 전진으로 반영한 뒤, 두 결과물만 커밋·푸시한다.

## 사진·형상 판정 배치

| 배치 | 앱 운동 | 운동 ID | 앱 3D 모델 키 |
|---|---|---|---|
| 1 (풀다운·랫풀다운·어시스트) | 어시스티드 머신 풀업 | `assisted_pull_up` | `assisted_pullup` |
| 1 | 어시스티드 머신 친업 | `assisted_chin_up` | `assisted_chin_up` |
| 1 | 랫풀다운 | `lat_pull_down` | `lat_pulldown~g=lat` |
| 1 | 머신 풀다운(핀식) | `machine_pulldown_pin` | `lever_pulldown~m=pin` |
| 1 | 원암 머신 풀다운(핀식) | `single_arm_machine_pulldown_pin` | `lever_pulldown~m=pin_single` |
| 1 | 머신 풀다운(플레이트식) | `machine_pulldown_plate` | `lever_pulldown~m=plate` |
| 1 | 머신 프론트 풀다운(핀식) | `machine_front_pulldown_pin` | `pulldown_machine~m=pin` |
| 1 | 머신 프론트 풀다운(플레이트식) | `machine_front_pulldown_plate` | `pulldown_machine~m=plate` |
| 1 | 원암 머신 풀다운(플레이트식) | `single_arm_machine_pulldown_plate` | `lever_pulldown~m=plate_single` |
| 1 | 언더 그립 랫풀다운 | `reverse_lat_pull_down` | `lat_pulldown~g=straight` |
| 1 | 머신 시티드 로우(핀식) | `seated_row` | `seated_row_machine` |
| 1 | 맥 그립 랫풀다운 | `mag_grip_lat_pulldown` | `lat_pulldown~g=mag` |
| 1 | 머신 풀오버 | `machine_pullover` | `pullover_machine` |
| 1 | 와이드 풀다운 머신 | `wide_pulldown_machine` | `wide_pulldown_machine` |
| 1 | 머신 티바 로우 | `machine_tbar_row` | `tbar_row_machine` |
| 1 | 핵스쿼트 | `hack_squat` | `hack_squat` |
| 2 (로우·풀오버·슈러그·바이킹 프레스) | 라잉 티바 로우 | `lying_tbar_row` | `chest_supported_tbar` |
| 2 | 원암 머신 시티드 로우(핀식) | `single_arm_machine_seated_row` | `seated_row_machine~m=single` |
| 2 | 머신 프리처 컬 | `preacher_curl` | `preacher_machine` |
| 2 | 원암 머신 시티드 로우(플레이트식) | `single_arm_plate_loaded_row` | `plate_row~m=single` |
| 2 | 머신 하이 로우 | `high_row_machine` | `high_row_plate` |
| 2 | 원암 머신 하이 로우 | `single_arm_high_row_machine` | `high_row_plate~m=single` |
| 2 | 하이퍼익스텐션 | `hyperextension` | `hyperextension` |
| 2 | 뉴트럴 그립 랫풀다운 | `v_bar_lat_pulldown` | `lat_pulldown~g=neutral` |
| 2 | 비하인드넥 랫풀다운 | `behind_neck_lat_pulldown` | `lat_pulldown~m=behind_neck` |
| 2 | 머신 숄더 프레스(플레이트식) | `machine_shoulder_press_plate` | `shoulder_press_machine` |
| 2 | 머신 슈러그 | `machine_shrug` | `shrug_machine` |
| 2 | 바이킹 프레스 | `viking_press` | `viking_press` |
| 2 | 스미스 JM 프레스 | `smith_jm_press` | `smith_jm_press` |
| 3 (프레스·팔·어깨 고립) | 체스트 프레스(핀식) | `chest_press` | `chest_press_variants~m=pin` |
| 3 | 머신 플라이 | `machine_fly` | `pec_deck~m=fly` |
| 3 | 머신 트라이셉스 익스텐션(핀식) | `machine_triceps_extension` | `machine_triceps_extension` |
| 3 | 스미스 스탠딩 숄더 프레스 | `smith_shoulder_press` | `smith_shoulder_press` |
| 3 | 머신 리버스 플라이 | `machine_reverse_fly` | `pec_deck~m=reverse` |
| 3 | 원암 머신 리버스 플라이 | `single_arm_reverse_pec_deck` | `pec_deck~m=reverse_single` |
| 3 | 머신 레그 프레스 | `leg_press` | `leg_press_45` |
| 3 | 인클라인 체스트 프레스(핀식) | `incline_machine_chest_press_pin` | `chest_press_variants~m=incline_pin` |
| 3 | 인클라인 체스트 프레스(플레이트식) | `incline_machine_chest_press_plate` | `chest_press_variants~m=incline_plate` |
| 3 | 디클라인 체스트 프레스 | `decline_machine_chest_press` | `chest_press_variants~m=decline` |
| 3 | 머신 플랫 벤치 프레스 | `flat_machine_bench_press` | `chest_press_variants~m=flat_bench` |
| 3 | 머신 인클라인 벤치 프레스 | `incline_machine_bench_press_plate` | `chest_press_variants~m=lying_incline` |
| 3 | 머신 디클라인 벤치 프레스 | `decline_machine_bench_press_plate` | `chest_press_variants~m=lying_decline` |
| 3 | 머신 시티드 로우(플레이트식) | `machine_row_plate` | `plate_row` |
| 3 | 머신 레터럴 레이즈 | `machine_lateral_raise` | `lateral_raise_machine` |
| 3 | 원암 머신 레터럴 레이즈 | `single_arm_machine_lateral_raise` | `lateral_raise_machine~m=single` |
| 3 | 어시스티드 딥스 | `assisted_dip` | `assisted_dip` |
| 4 (스미스·45° 레그프레스·앉은 하체) | 스미스 시티드 숄더 프레스 | `smith_seated_shoulder_press` | `smith_seated_shoulder_press` |
| 4 | 머신 숄더 프레스(핀식) | `machine_shoulder_press` | `shoulder_press_machine~m=pin` |
| 4 | 시티드 레그 컬 | `seated_leg_curl` | `seated_leg_curl` |
| 4 | 레그 익스텐션 | `leg_extension` | `leg_extension` |
| 4 | 힙 어덕션(이너 타이) | `hip_adduction` | `hip_adductor` |
| 4 | 힙 어브덕션(아웃 타이) | `hip_abduction` | `hip_abductor` |
| 4 | 스미스 스쿼트 | `smith_squat` | `smith_squat` |
| 4 | 스미스 플랫 벤치프레스 | `smith_flat_bench_press` | `smith_flat_bench_press` |
| 4 | 스미스 인클라인 벤치프레스 | `smith_incline_bench_press` | `smith_incline_bench_press` |
| 4 | 체스트 프레스(플레이트식) | `machine_chest_press_plate` | `chest_press_variants~m=plate` |
| 4 | 스미스 클로즈그립 벤치프레스 | `smith_close_grip_bench_press` | `smith_close_grip_bench_press` |
| 4 | 스미스 디클라인 클로즈그립 벤치프레스 | `smith_decline_close_grip_bench_press` | `smith_decline_close_grip_bench_press` |
| 4 | 머신 딥스 | `machine_dip` | `dip_machine` |
| 5 (나머지 하체·토르소 로테이션) | 펜듈럼 스쿼트 | `pendulum_squat` | `pendulum_squat` |
| 5 | 수평 레그프레스(핀식) | `leg_press_horizontal` | `leg_press_horizontal` |
| 5 | 싱글 레그프레스 | `single_leg_press` | `leg_press_45` |
| 5 | 벨트 스쿼트 | `belt_squat` | `belt_squat` |
| 5 | 라잉 레그컬 | `lying_leg_curl` | `lying_leg_curl` |
| 5 | 스탠딩 레그컬 | `standing_leg_curl` | `standing_leg_curl` |
| 5 | 머신 힙쓰러스트 | `hip_thrust_machine` | `hip_thrust_machine` |
| 5 | 머신 글루트 킥백 | `machine_glute_kickback` | `glute_kickback_machine` |
| 5 | 스탠딩 카프레이즈 | `standing_calf_raise` | `standing_calf` |
| 5 | 시티드 카프레이즈 | `seated_calf_raise` | `seated_calf` |
| 5 | 레그프레스 카프레이즈 | `leg_press_calf_raise` | `leg_press_calf` |
| 5 | 머신 토르소 로테이션 | `machine_torso_rotation` | `torso_rotation_machine` |

## S3 단독 조사 진행 (최신)

- **배치 1 완료** · 누적 16/71. MTSFP 이중 스택, SPLPD 가슴 받침, PL-TBR 중간 적재봉 확인. HS-PD는 앱의 표시 부품까지 대조했으나 실물 핀 면은 보류.
- **배치 2 완료** · 누적 29/71. 원암 로우의 프레임 중앙·스미스 JM 수직 경로 확인. Gymleco 038의 두 그립 중 앱에는 평행 그립만 있음.
- **배치 3 완료** · 누적 46/71. 플라이 겸용기는 사용자가 돌아앉는 방향을 구분. 스탠딩 스미스의 걸쇠, 원암 레터럴의 반대 그립, 레터럴 발판, 암 익스텐션·어시스트 딥스 타워 등을 현행 파츠와 대조.
- **배치 4 완료** · 누적 59/71. 스미스 6종의 수직 경로, 오른쪽 타워인 숄더·딥스, DRAX 4개 기종의 타워 위치와 확인 가능한 핀 면을 구분.
- **배치 5 완료** · 누적 71/71. GO-S70의 이동 좌석, YETI의 분리 발판, NT-T-BSQ의 두 높이 적재봉, PLS-0700의 골반 벨트, PL-CALF의 가동 좌판을 P1로 기록. IF9326의 좌우 타워 차이는 P2. 라잉 컬·토르소의 가려진 핀 면과 045의 봉 체결 위치는 확정하지 않았다. 단독으로 제조사 도해·사양, 기존 동일 기종 사진 판정과 현행 앱 부품·동작을 대조했다. 링크 응답을 새 사진의 육안 판정으로 간주하지 않았다.

## 최종 대조 결과 · 2026-12-01

- 앱에서 장비가 ‘머신’인 **71개 운동 ID·이름**과 기준표 **71행**이 정확하게 일치한다. 배치별 16+13+17+13+12개로 누락·중복이 없고 모든 행에 8개 열이 있다. 한 운동에는 한 기종만 연결했고, 여러 그립·자세가 본체를 공유해 기준 제품은 **51기종**이다.
- 71개 모두 카메라 설정과 앱 모델 키가 있고, 모델 키는 위 배치 목록 및 폰 묶음의 실제 운동 데이터(JSON·WGM)와 일치한다. 최종 검사 시점에도 위에 적은 앱 매니페스트 지문이 같았다. 실기기 화면을 재생했다는 뜻은 아니다.
- 확정된 차이가 있는 운동은 **23개(P1 12개, P2 11개)**다. 같은 운동에서 두 차이가 나온 경우 운동 수는 한 번만 셌다. 차이·보류·일치 설명의 기준표 링크 48곳이 모두 해당 행으로 이어진다. 보류를 차이로 세지 않았다.
- 기존 핀 표에 있는 조사 대상 30개 중 마지막 배치에 해당하는 것은 수평 프레스·라잉 컬·글루트 킥백·스탠딩 카프·토르소 5개다. 기존 지시가 이미 반영된 핀 면은 재수정 대상으로 세지 않았다.
- 기준표의 링크 정의 **106개**(제품 51·사진 51·도해/사양서 4)는 모두 사용된다. 앞 배치에서 응답·형식을 확인한 77개에 이어, DRAX 시티드 컬의 리디렉션 최종 페이지에서 ‘Welliv Seated Leg Curl’을 확인했다. 마지막 28개도 정상 응답했고 사진 12개의 파일 형식·크기와 PDF 4개의 본문 형식을 확인했다.
- 결과물은 조사 문서뿐이다. 앱·3D 에셋 변경, 앱 빌드·배포는 하지 않았다.
