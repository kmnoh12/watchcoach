# 공용 옷장 (wardrobe)

조연 캐릭터가 같이 쓰는 옷이야. 옷 원본은 `promo/cast/wardrobe.blend`에 한 벌씩 있고, 입힐 때 몸에서 치수를 재서 크기를 맞춰. 저장된 치수는 `promo/cast/wardrobe_sizes.json`에 있어.

- `wear_garment.py`: 옷을 캐릭터에 입혀. 크기 맞춤, 몸에 닿는 곳 정리, 단추·지퍼 같은 부속, 스킨 가중치까지 한 번에 해.
- `build_wardrobe.py`: 옷 원본을 패턴에서 다시 만들어. 옷 모양을 고쳤을 때만 써.
- `garments.py`, `outfits.py`: 옷 패턴과 원단. `outfits.py`에는 빨강 멸치와 188 트레이너 옷이 있고, 도구는 여기서 전체 옷 목록을 읽어. `garment_kit.py`, `realcloth.py`: 위 두 도구가 쓰는 부품.
- `textures.py`: 원단 타일을 `work/wardrobe_tex`에 만들어(`python3`, numpy, Pillow). `build_wardrobe.py`를 돌릴 때만 필요해.

```sh
# 입히기 (원본 파일을 바로 덮지 말고 사본으로 저장해 확인해)
blender -b promo/models/extra_grandma.blend -P promo/tools/wardrobe/wear_garment.py -- \
  --garments grandma_shirt,grandma_pants,grandma_vest,grandma_shoes --armature Extra_grandma \
  --remove Shirt,Vest,Pants,Shoes --out work/extra_grandma_try.blend --audit
# 할배
blender -b promo/models/extra_grandpa.blend -P promo/tools/wardrobe/wear_garment.py -- \
  --garments grandpa_fleece,hiking_pants,trek_shoes --armature Extra_grandpa \
  --remove Top,Pants,Shoes --out work/extra_grandpa_try.blend
# 할줌마
blender -b promo/models/extra_ajumma.blend -P promo/tools/wardrobe/wear_garment.py -- \
  --garments ajumma_jacket,joggers,run_shoes --armature Extra_ajumma \
  --remove Jacket,Pants,Shoes --out work/extra_ajumma_try.blend
# 빨강 멸치 (정본은 cast_library 안에 있어. 결과 파일을 확인한 뒤에만 교체해)
blender -b promo/cast/cast_library.blend -P promo/tools/wardrobe/wear_garment.py -- \
  --garments red_compression,red_sweatpants,red_shoes --armature Extra_red \
  --remove Shirt,Pants,Shoes --out work/cast_library_try.blend
# 188 트레이너
blender -b promo/models/trainer_188.blend -P promo/tools/wardrobe/wear_garment.py -- \
  --garments t188_tee,t188_shorts,t188_shoes --armature Trainer_188 \
  --remove Shirt,Shorts,Shoes --out work/trainer_188_try.blend
# 크기 조절: --size grandma_vest:chest=1.05,body_len=.98   저장된 치수 쓰기: --use-saved
# 원본 다시 만들기 (조끼만)
blender -b promo/models/extra_grandma.blend -P promo/tools/wardrobe/build_wardrobe.py -- promo/cast/wardrobe.blend grandma_vest
```

지킬 것:
- **체형은 시트를 따라가지 마.** 착장 시트는 AI가 그린 그림이라 몸이 실제 모델보다 두껍게 나왔어. 시트는 옷 참고용이고, 마른 로우폴리 몸은 의도한 거야. 옷을 맞추려고 몸을 키우거나 고치지 마.
- 몸판에는 위팔 가중치를 주지 않아. 어깨 끈에만 쇄골 가중치를 조금 줘(`cloth_weights`). 팔을 들 때 옷이 풍선처럼 부푸는 걸 막는 규칙이야.
- 옷에 가려지는 피부는 몸의 `Tuck under clothes`, `Hide skin under clothes` 모디파이어가 렌더에서만 숨겨. 긴 바지 밑의 다리 피부와 상의 밑의 바지 윗부분도 렌더에서 숨겨. 뷰포트에서는 피부가 옷 밖으로 보일 수 있어. 몸 메시와 정점 순서는 그대로야.
- 조끼의 `Arm up l/r` 셰이프 키는 팔을 들면 조끼를 살짝 올려. 드라이버가 팔꿈치와 골반 사이의 거리로 움직여.
- `grandma_*`는 `Extra_grandma`, `grandpa_fleece`·`hiking_pants`·`trek_shoes`는 `Extra_grandpa` 몸에 맞춰 만든 옷이야. 다른 몸에 입히면 팔 든 자세와 앉은 자세를 스틸로 꼭 확인해.
- `ajumma_jacket`·`joggers`·`run_shoes`는 `Extra_ajumma` 몸에 맞춘 옷이야.
- **할줌마가 팔을 내린 자세**에서는 포즈 라이브러리 자세를 적용한 뒤 양쪽 위팔을 바깥으로 8도씩 더 벌려. 골반이 넓어서 그대로 두면 맨몸끼리도 팔이 엉덩이에 26mm 파고들어. 몸이나 공용 포즈는 고치지 마.
- **할줌마 아마추어는 배율 1로 유지해.** 재킷의 `Arm 66/92/130/170 l/r` 셰이프 키가 어깨 솔기를 펴 주는데, 드라이버가 팔꿈치와 골반 사이의 월드 거리로 움직여. 배율을 바꾸면 엉뚱한 팔 높이에서 켜져.
- `red_compression`·`red_sweatpants`·`red_shoes`는 `Extra_red` 몸에 맞춘 옷이야. 어깨 보정 키는 `scale_free` 방식이라 캐릭터 배율을 바꿔도 맞게 켜져. 할줌마 재킷은 예전 방식(배율 1 전용) 그대로야.
- `Extra_red`를 다른 장면에 가져올 때는 `Extra_red_Shirt`, `Extra_red_Pants`, `Extra_red_Shoes`도 같이 가져와. 몸만 가져오면 옷에 가려질 피부가 렌더에서 빠져서 몸에 구멍이 보여. 몸만 필요하면 몸의 `Hide skin under clothes`와 `Tuck under clothes` 모디파이어를 꺼.
- `t188_tee`·`t188_shorts`·`t188_shoes`는 `Trainer_188` 몸(배율 1.0817)에 맞춘 옷이야. 신발 속 발목(`ankle`)과 목 뒤 한 점(`tuck_points`)은 렌더에서만 안으로 넣어. 이 값은 옷 설정에 들어 있어서 다시 만들 때 따로 할 일은 없어.
- 몸만 가져오면 렌더에서 구멍이 보이는 건 다섯 명(할매, 할배, 할줌마, 빨강 멸치, 188) 모두 같아. 옷을 항상 같이 가져와.
