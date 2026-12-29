# `tools/hr_lab/` — 25 Hz 손목 PPG 심박 추정·발 박자 제거 검증 스크립트

삼성 Health Sensor SDK 조건(`PPG_CONTINUOUS` 25 Hz, `ACCELEROMETER_CONTINUOUS` 25 Hz)에 맞춰 공개 손목 PPG 자료로 실시간(인과) 심박 추정 알고리즘 3종을 비교·평가하는 오프라인 검증 도구다.

## 구성
- `resample.py`: 원시 PPG/가속도 신호의 에일리어싱 방지 25 Hz 리샘플링
- `loaders.py`: 공개 자료 4종(IEEE SPC 2015, PhysioNet Wrist PPG, PPG-DaLiA, GalaxyPPG) 로더 및 사람 단위 dev/test 고정 분할
- `cache_25hz.py`: 25 Hz 전처리 캐시(`work/hr-ppg/cache_25hz/`) 생성·조회
- `algorithms.py`: 인과 실시간 추정기 3종
  - `simple_fft` (가): 가속도 무시, 단순 밴드패스 FFT 최고점
  - `acc_cancel_track` (나): 시간영역 다채널 가속도(3축+크기, 인과 FIR 릿지 회귀) 제거 + 가속도 배음 감쇠 + 인과 전방 베이지안 격자 추적 + `'모름'` 판정
  - `wfpv_online` (다): Temko (2017, IEEE TBME) 기반 인과 온라인 이중 위너 필터(축별 가속도 스펙트럼) + 위상 보코더 + 전방 베이지안 추적 + `'모름'` 판정
- `metrics.py`: 활동별·구간별(발 박자 붙음, 심박≈걸음, 심박>걸음+20, 시작 직후, 급상승) 평가 지표
- `evaluate.py`: CLI 평가 실행기

## 실행 예시
```bash
# 25 Hz 캐시 생성 (work/hr-ppg/datasets/에 자료 압축 해제 후)
python3 -m tools.hr_lab.cache_25hz

# 개발군(dev) 또는 확인군(test) 평가
python3 -m tools.hr_lab.evaluate --split test --out-json work/hr-ppg/test_final.json
```
