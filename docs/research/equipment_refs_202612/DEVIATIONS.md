# 현행 앱 3D에서 실물 기준과 다른 점

2026-12-01 · [기종별 실물·사진](REFERENCES.md). **P1**은 하중 경로나 사용자 접촉면·가동부가 달라지는 차이, **P2**는 스택·선택면·프레임 위치 등 외형 차이. **보류**는 차이로 집계하지 않는다. 실제 기구를 정한 뒤의 비교이지 이 운동에 가능한 다른 설계를 오류로 단정한 것은 아니다.

앱 쪽은 로컬 폰 뷰어의 운동별 파츠·시작 위치·동작별 변환과 실제로 대체 표시되는 부품을 기준으로 했다. 옛 비교 캡처나 수정 전 지시만으로 차이를 확정하지 않았다. 실기기 구동 검증이나 앱 수정은 하지 않았다.

**먼저 볼 운동:** 71개 중 기준 기종과의 차이를 확인한 운동은 **23개**다. 이 중 **12개(P1)**는 움직이는 좌판·썰매, 몸에 닿는 패드·그립, 중량을 거는 자리 등 운동 자체에 보이는 차이가 있어 우선순위가 높다. 다음 **11개(P2)**는 타워 위치·프레임·저항 전달 방식 등에서 차이가 있다. 운동 ID를 중복 없이 센 수치라, 아래에서 한 항목에 묶인 두 운동도 둘로 센다. 나머지 운동의 모든 치수가 같다는 뜻은 아니다.

## 배치 1 · 16개 운동

- ✅ **완료 2026-12-02 ([acc1885](https://github.com/kmnoh12/watchcoach/commit/acc1885973bd4e8a869b7e59887be323478a084e)): 사용자 왼쪽에 두 번째 키트 타워(선택면 좌석 쪽, 선택핀 포함)와 쉬는 쪽 아래 도르래·케이블, 바닥 연결대를 추가.** **P1 · 원암 핀식 풀다운 — 독립 중량탑 하나가 빠짐.** [`single_arm_machine_pulldown_pin`](REFERENCES.md#ref-single_arm_machine_pulldown_pin) · MTSFP는 좌우 암마다 스택이 따로 있다. 앱에는 쉬는 쪽 레버는 있지만 오른쪽 앞 타워 1개와 선택핀 1개뿐이다. 빠진 것은 반대편 하중 경로다. 두 핀의 각도까지 추정할 근거는 없다.
- ✅ **완료 2026-12-02 (p3c): 허벅지 롤러 기둥 위로 이어지는 지지대와 10° 경사 가슴패드·백플레이트를 추가(인체 동작·그립 유지, 전 프레임 충돌 변화 없음).** **P1 · 플레이트 프론트 풀다운 — 가슴 지지가 다름.** [`machine_front_pulldown_plate`](REFERENCES.md#ref-machine_front_pulldown_plate) · SPLPD 공식 사양과 제품 사진에는 앞으로 기댈 경사 가슴패드가 있다. 앱은 좌판 앞 수평 허벅지 롤러와 조절 기둥을 두되 가슴 높이의 패드는 두지 않는다. 실물을 따르려면 상체 접촉점부터 달라진다.
- ✅ **완료 2026-12-02 ([865e30b](https://github.com/kmnoh12/watchcoach/commit/865e30b12763b8d31e9524a227faa79e573fbca3)): 피벗 쪽 중간 좌우 적재봉을 가동 레버에 추가.** **P1 · 스탠딩 티바 로우 — 두 번째 하중 위치가 없음.** [`machine_tbar_row`](REFERENCES.md#ref-machine_tbar_row) · PL-TBR는 앞 끝 외에 피벗에 가까운 중간 좌우 봉에도 중량을 실어 저항비를 바꾼다. 앱의 가동 적재봉은 중앙 1개뿐이고 뒤 양옆 봉은 베이스에 고정돼 있다. 보관봉을 적재봉으로 세지 않았다.
- ✅ **완료 2026-12-02 ([865e30b](https://github.com/kmnoh12/watchcoach/commit/865e30b12763b8d31e9524a227faa79e573fbca3)): 두 타워를 사용자 왼쪽으로 옮김, 선택면은 좌석 쪽 유지.** **P2 · 양팔 핀식 풀다운 2종 — 타워가 반대편.** [`machine_pulldown_pin`](REFERENCES.md#ref-machine_pulldown_pin), [`machine_front_pulldown_pin`](REFERENCES.md#ref-machine_front_pulldown_pin) · HS-FPD는 좌판·허벅지 받침을 운동 방향으로 맞추면 왼쪽이다([제조사 도해](https://kb.cybexintl.com/Owners_Manuals/Strength/Hammer_Select_9510901.pdf#page=28)). 앱은 둘 다 오른쪽(프레임 중심선에서 약 76·74 cm). 두 모델의 정면 축은 서로 반대다. 선택면은 이미 사용자 쪽으로 열려 있어 과거의 회전 지시를 중복 적용하지 않는다.
- **P2 · 풀오버 — 저항 전달 구조가 다름.** [`machine_pullover`](REFERENCES.md#ref-machine_pullover) · 앱에도 팔꿈치 롤러와 양쪽 적재봉이 움직이므로 옛 ‘스택식’ 문제는 해소됐다. 다만 앱은 팔꿈치 암과 하중 암이 직접 돌아가고, SPE-PL-3060은 이중 가변 캠과 두 케이블로 저항을 전달한다.
- **보류 · 케이블식 랫풀다운의 중량핀 면.** [`lat_pull_down`](REFERENCES.md#ref-lat_pull_down), [`reverse_lat_pull_down`](REFERENCES.md#ref-reverse_lat_pull_down), [`mag_grip_lat_pulldown`](REFERENCES.md#ref-mag_grip_lat_pulldown) · 앱에서 실제로 그리는 노란 선택손잡이는 스택 중심 Y=0.580 m보다 좌석(Y=−0.660 m)에 가까운 Y=0.425 m에 있다. HS-PD의 번호열은 오른쪽 옆면 후보지만 핀 머리 단면은 불명확해 불일치를 확정하지 않는다.

## 배치 2 · 13개 운동

- ✅ **완료 2026-12-02 ([865e30b](https://github.com/kmnoh12/watchcoach/commit/865e30b12763b8d31e9524a227faa79e573fbca3)): 좌우 손잡이 기둥에 가로 그립 추가.** **P1 · 바이킹 프레스 — 그립 선택지가 한 방향뿐.** [`viking_press`](REFERENCES.md#ref-viking_press) · Gymleco 038은 평행·가로 그립을 각각 치수로 명시한다. 앱의 손에 닿는 원통 두 개는 길이 약 19 cm로, 둘 다 앞뒤로만 뻗는다. 좌우 가로바는 손잡이보다 뒤의 구조 연결부다. 좌우 원판봉은 이미 있다.
- **보류 · 뉴트럴·비하인드넥 랫풀다운.** [`v_bar_lat_pulldown`](REFERENCES.md#ref-v_bar_lat_pulldown), [`behind_neck_lat_pulldown`](REFERENCES.md#ref-behind_neck_lat_pulldown) · 두 변형도 앱의 실제 중량핀 손잡이는 좌석 쪽이다. HS-PD의 핀 머리는 가려져 있어 배치 1과 같이 실물과의 불일치를 확정하지 않는다.
- **차이 아님 · 원암 시티드 로우와 스미스 JM.** [`single_arm_machine_seated_row`](REFERENCES.md#ref-single_arm_machine_seated_row)는 좌판·가슴패드·타워 중심이 동일한 좌우 축(X=0)에 있고 선택면도 이미 좌석 쪽이다. [`smith_jm_press`](REFERENCES.md#ref-smith_jm_press)는 바가 위아래로 500 mm 움직이는 동안 전후 이동이 없어 G1-FW161의 수직 경로와 맞는다.

## 배치 3 · 17개 운동

- ✅ **완료 2026-12-02 (p3c): 양쪽 직립 기둥의 11단 바 걸림 톱니(rack tooth)와 베어링 뒤쪽 걸쇠 암·끝단을 추가(동작·바 경로 유지, 충돌 변화 없음).** **P1 · 스미스 스탠딩 숄더 프레스 — 바를 거는 구조가 생략됨.** [`smith_shoulder_press`](REFERENCES.md#ref-smith_shoulder_press) · G1-FW161 실물 프레임에는 바를 걸 높이가 여러 곳에 있다. 앱의 이 랙은 두 직립 기둥과 매끈한 레일·상하 마운트만 있고 바 양끝에 걸쇠나 기둥에 높이별 걸림점이 없다. JM 프레스 등 다른 스미스 랙까지 일괄 변경할 문제가 아니다.
- ✅ **완료 2026-12-02 (p3c): 사용하지 않는 왼쪽의 정지 레버·캠·베어링·그립을 새 파츠로 추가(활성 암·기구 외형·키트 타워 유지, 충돌 변화 없음).** **P1 · 원암 레터럴 레이즈 — 반대편 손잡이가 사라짐.** [`single_arm_machine_lateral_raise`](REFERENCES.md#ref-single_arm_machine_lateral_raise) · 334는 사용하지 않는 쪽도 포함해 좌우 손잡이가 달린 기구다. 앱에서는 한쪽 레버·그립만 남고 반대쪽엔 고정 지주만 있다. 안 쓰는 손잡이도 실물에서는 없어지지 않는다. 실물 한쪽만 독립 구동되는지는 단정하지 않는다.
- ✅ **완료 2026-12-02 (p3c): 중앙 발판 양옆에 334 실물과 같은 단차 높이 조절용 좌우 보조 발판·지지대를 새 파츠로 추가(암 외형·키트 타워·그립 유지, 충돌 변화 없음).** **P1 · 스탠딩 레터럴 레이즈 2종 — 키를 맞추는 발판이 다름.** [`machine_lateral_raise`](REFERENCES.md#ref-machine_lateral_raise), [`single_arm_machine_lateral_raise`](REFERENCES.md#ref-single_arm_machine_lateral_raise) · 334의 서로 다른 디딤 높이와 달리 앱 발판은 상면 약 8 cm의 단판이다. 좌우 지주의 높이 조절부는 있지만 사람이 서는 높이를 나누지 않는다.
- ✅ **완료 2026-12-02 (p3a): 중량탑을 등 뒤(X=−0.27, Y=0.79)에서 착석자 오른쪽 좌석 옆(X=−0.60, Y=0.26)으로 옮기고 풀리·케이블·피벗 붐·등받이 암·바닥 연결대를 맞춤(선택면 +x 유지, 충돌 17→17 동일).** **P2 · 트라이셉스 익스텐션 — 타워가 등 뒤로 물러남.** [`machine_triceps_extension`](REFERENCES.md#ref-machine_triceps_extension) · 12080의 좌석 옆 중량탑과 대조하면 앱에는 오른쪽 성분(27 cm)보다 좌판 중심에서 뒤로 물러난 거리(약 58 cm)가 더 크다. 팔꿈치 축을 이루는 앞 패드·양손 레버는 존재한다. 스택을 옮기는 것과 핀 면을 더 돌리는 것은 별개다.
- ✅ **완료 2026-12-02 (p3a): 중량탑을 무릎판 앞 정중앙(X=0.00, Y=−1.69)으로 옮기고 상부 도르래·케이블·캐리지 연결 고리를 중심선에 정렬, 바닥 가로대를 좌우 대칭으로 정리(선택면 +y 유지, 충돌 37→35).** **P2 · 어시스티드 딥스 — 무릎판 중심에서 옆으로 치우친 타워.** [`assisted_dip`](REFERENCES.md#ref-assisted_dip) · GK-8220의 좌우 발판 사이 앞 중심선 부근과 달리 앱 타워는 무릎판의 중심선에서 사용자 왼쪽 57 cm에 있다. 선택면은 이미 무릎판 쪽. 사진에서 가려진 핀 각도는 결론내리지 않는다.
- ✅ **완료 2026-12-02 (group b, `fit_app3d_deviations_p3b.py`): 등판 패드·지지 레일을 머리 쪽(+Y)으로 5° 기울이고 전후 지주 높이를 맞춤(동작·그립 무변경).** **P2 · 수평 벤치 프레스 — 작은 등판 각도 차이.** [`flat_machine_bench_press`](REFERENCES.md#ref-flat_machine_bench_press) · IL-HBP 제조사 사양은 5°지만 앱은 긴 등판의 앞뒤 높이가 같은 수평 배치다. 좌우 독립 프레스나 원판 경로가 다른 것은 아니다.
- **차이 아님 · 인클라인 핀식 프레스와 리버스 플라이.** [`incline_machine_chest_press_pin`](REFERENCES.md#ref-incline_machine_chest_press_pin)의 스택은 앱에도 두 개이고 선택면 모두 발 방향이다. [`machine_reverse_fly`](REFERENCES.md#ref-machine_reverse_fly), [`single_arm_reverse_pec_deck`](REFERENCES.md#ref-single_arm_reverse_pec_deck)의 기존 핀 회전도 이미 반영됐다.

## 배치 4 · 13개 운동

- ✅ **완료 2026-12-02 ([49d30eb](https://github.com/kmnoh12/watchcoach/commit/49d30eb)): 레그 익스텐션·시티드 레그 컬 타워와 구동 암·도르래·케이블을 착석자 오른쪽(-X)으로 옮김(익스텐션 핀 면 +X 좌석 쪽, 컬 핀 면 -Y 보류 유지).** **P2 · 레그 익스텐션·시티드 레그 컬 — 무게를 고르는 쪽이 반대.** [`leg_extension`](REFERENCES.md#ref-leg_extension), [`seated_leg_curl`](REFERENCES.md#ref-seated_leg_curl) · DRAX의 두 단독 기종은 각각 자기 좌판 **오른쪽**에 타워가 있다. 앱은 좌판 중심선에서 각각 **왼쪽 90 cm·78 cm**다. 익스텐션 선택면은 이미 좌석 쪽이다. 컬은 실물의 허벅지 고정대가 핀 머리를 가려, 타워 위치 차이와 별개로 핀 회전은 보류한다.
- ✅ **완료 2026-12-02 ([62a1008](https://github.com/kmnoh12/watchcoach/commit/62a1008)): 힙 어덕션·어브덕션 타워와 도르래·케이블·바닥 프레임을 양다리 사이 앞 정중앙(X=0, Y=-0.82)으로 옮김(선택면 +Y 좌석 쪽 유지).** **P2 · 힙 어덕션·어브덕션 — 앞 타워가 중심선에서 벗어남.** [`hip_adduction`](REFERENCES.md#ref-hip_adduction), [`hip_abduction`](REFERENCES.md#ref-hip_abduction) · Welliv Pro 내전기와 외전기의 타워는 각각 좌우 다리 암 사이 앞 중앙이다. 앱의 두 타워는 프레임 중심선에서 사용자 **오른쪽 80 cm**에 있다. 선택면이 좌석을 보게 하는 변경은 이미 반영됐다.
- **차이 아님 · 숄더 프레스·딥스의 선택면, 스미스의 레일 방향.** [`machine_shoulder_press`](REFERENCES.md#ref-machine_shoulder_press), [`machine_dip`](REFERENCES.md#ref-machine_dip)는 오른쪽에서 좌석 쪽을 보는 선택면이 실물과 맞다. [`smith_seated_shoulder_press`](REFERENCES.md#ref-smith_seated_shoulder_press), [`smith_squat`](REFERENCES.md#ref-smith_squat), [`smith_flat_bench_press`](REFERENCES.md#ref-smith_flat_bench_press), [`smith_incline_bench_press`](REFERENCES.md#ref-smith_incline_bench_press), [`smith_close_grip_bench_press`](REFERENCES.md#ref-smith_close_grip_bench_press), [`smith_decline_close_grip_bench_press`](REFERENCES.md#ref-smith_decline_close_grip_bench_press)의 앱 바는 모두 전후 이동이 0이다. 벤치가 기울어도 G1-FW161의 가이드까지 기울지는 않는다.

## 배치 5 · 12개 운동

### 확인된 차이: 가동부·접촉면(P1) 우선, 그다음 배치(P2)

- **P1 · 수평 레그프레스 — 움직이는 쪽이 반대.** [`leg_press_horizontal`](REFERENCES.md#ref-leg_press_horizontal) · GO-S70 설명서 3쪽의 시작·끝 도해를 바닥 프레임에 맞춰 비교하면 발판은 같은 자리에 있고 좌판·등받이 지지부와 상체가 물러난다. 앱은 좌판·등판이 고정이고 발판이 수평 **205 mm** 움직인다. 시작 위치를 조절하는 기능과 반복 중 움직임을 구별했다. 오른쪽 타워와 좌석을 보는 선택면은 이미 맞다.
- **P1 · 싱글 레그프레스 — 좌우 발판을 따로 밀 수 없음.** [`single_leg_press`](REFERENCES.md#ref-single_leg_press) · STORM YETI는 뒤 잠금쇠로 두 발판을 분리·연결하며 작동 적재봉은 총 4개다. 앱은 양발 레그프레스와 같은 모델로, 폭 **80 cm**의 한 장짜리 발판과 좌우 한 쌍의 봉이 함께 움직인다. 공용 발판을 한 발로 미는 운동이 잘못된 게 아니라, 기준 기종의 독립 썰매가 표현되지 않은 것이다.
  - **건너뜀 2026-12-02 (p3c):** `single_leg_press`가 양발 `leg_press`(gym80 4023)와 같은 단일 클립(`leg_press_45`, 기구·인체 모션 공용)을 쓰기 때문에 `leg_press`를 바꾸지 않거나 인체 모션/클립을 분리하지 않고는 독립 썰매·4적재봉(STORM YETI)을 적용할 수 없음.
- ✅ **완료 2026-12-02 (p3c): 가동 레버 중간의 저항비 조절용 좌우 작동봉 1쌍과 피벗 뒤 균형추 연장 암·좌우 균형추봉 1쌍을 추가(동작·그립 유지, 충돌 변화 없음; 3단 경사 발판은 인체 발 자세 변경 필요해 미적용).** **P1 · 벨트 스쿼트 — 저항을 바꾸는 적재 위치가 없음.** [`belt_squat`](REFERENCES.md#ref-belt_squat) · NT-T-BSQ는 위·아래 작동봉 총 4개 중 어디에 싣느냐에 따라 저항이 달라진다. 뒤 2개는 시작 저항을 덜어주는 **균형추용**이다. 앱은 중앙 레버에 같은 높이의 좌우 작동봉 한 쌍만 있다. 발판도 실물은 3단으로 기울기를 고를 수 있지만 앱에는 좌우 고정 발판 한 자세만 표현된다. 과거 캡처의 ‘어깨로 받는 기구’ 판정은 현행 모델 근거로 쓰지 않았다.
- **P1 · 머신 힙쓰러스트 — 골반을 잡는 부품이 다름.** [`hip_thrust_machine`](REFERENCES.md#ref-hip_thrust_machine) · PLS-0700의 곡면 허리패드 앞에서 골반을 감싸는 것은 두 위치로 채울 수 있는 패딩 벨트다. 앱은 폭 **53 cm**, 지름 약 **15 cm**의 원통형 가로 롤러가 골반에 닿는다. 양옆 작동봉은 약 26 cm 올라가고 뒤 보관봉은 정지하므로 ‘하중이 움직이지 않는다’는 문제가 아니다.
- **P1 · 시티드 카프레이즈 — 좌판이 반복 동작에 참여하지 않음.** [`seated_calf_raise`](REFERENCES.md#ref-seated_calf_raise) · PL-CALF 제조사는 뒤꿈치를 드는 동안 좌판이 사용자와 함께 회전해 체중도 저항에 기여한다고 설명한다. 앱 좌판과 발끝 받침은 고정이고 무릎패드와 앞 적재봉만 레버를 따라 움직인다. 바꿀 부분은 발판이 아니라 좌판의 연결이다.
- ✅ **완료 2026-12-02 (p3a): 중량탑과 피벗 기둥·킥백 암·바닥 프레임을 사용자 오른쪽(X=−0.78)으로 옮기고 선택면(+x)을 사용자 쪽으로 유지, 롤러 축을 오른쪽 암에서 기존 발바닥 롤러까지 연결(충돌 27→27 동일).** **P2 · 글루트 킥백 — 실물의 오른쪽 타워가 앱에서는 왼쪽.** [`machine_glute_kickback`](REFERENCES.md#ref-machine_glute_kickback) · IF9326 설명서 4쪽에서 디딤판에 서서 팔 받침을 바라보면 타워는 **오른쪽**, 앱에서는 **왼쪽**이다. 선택면은 이미 안쪽이므로 위치 차이를 핀 회전 차이로 한 번 더 세지 않는다.

### 보류: 실물에서 식별되지 않은 부분

- [`pendulum_squat`](REFERENCES.md#ref-pendulum_squat) · Gymleco 045의 사양서에 나온 봉 2개는 보관용이다. 앱에도 고정 발판과 회전하는 진자 암·등받이·작동봉이 있으므로, 옛 ‘사선 레일’ 판정은 현재와 다르다. 실물 작동봉의 정확한 체결 위치나 개수가 앱과 다른지는 보류한다.
- [`lying_leg_curl`](REFERENCES.md#ref-lying_leg_curl) · SS-LC와 앱의 왼쪽 타워는 맞다. 앱 선택면은 머리 방향이고 실물의 벤치 쪽 면은 후보일 뿐이다. 핀 머리가 보이지 않아 회전 차이를 확정할 수 없다.
- [`machine_torso_rotation`](REFERENCES.md#ref-machine_torso_rotation) · 앱 타워는 좌판 중심보다 사용자 **왼쪽 72 cm·뒤 33 cm**다. NT-OH-RT 실물 기록은 좌석 뒤 중앙 부근이지만 정확한 좌우 간격과 핀 면은 식별되지 않는다. 현행 앱은 좌판·발판·왼손 그립이 고정이고 오른손 그립과 팔꿈치 패드가 상부 암을 따라 돈다. 옛 ‘좌석도 함께 회전’ 판정을 적용하지 않는다.

### 차이로 세지 않은 경우

- [`standing_leg_curl`](REFERENCES.md#ref-standing_leg_curl)은 Legend 3175와 앱 모두 한쪽 발목 롤러와 원판봉 하나가 움직인다. 다른 스택식 기종이나 앉아서 하는 비교 영상은 제외했다. [`standing_calf_raise`](REFERENCES.md#ref-standing_calf_raise)는 HS18과 앱 모두 오른쪽 앞 타워·발받침 쪽 선택면이다. 사진 한 각도로 세밀한 사선 각도까지 같다는 뜻은 아니다.
- [`leg_press_calf_raise`](REFERENCES.md#ref-leg_press_calf_raise) · HSLLP 제조사는 같은 경사 발판에서 발 위치를 바꿔 카프레이즈를 하도록 안내한다. 앱도 좌석은 고정이고 발판과 적재봉이 **전후·높이 각각 39 mm**씩 함께 움직인다. 미국 사양의 보관봉 4개를 움직이는 봉 수로 읽어 차이를 만들지 않았다.
