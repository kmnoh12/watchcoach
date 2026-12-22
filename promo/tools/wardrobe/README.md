# 공용 옷장 (wardrobe)

조연 캐릭터가 같이 쓰는 옷이야. 옷 원본은 `promo/cast/wardrobe.blend`에 한 벌씩 있고, 입힐 때 몸에서 치수를 재서 크기를 맞춰. 저장된 치수는 `promo/cast/wardrobe_sizes.json`에 있어.

- `wear_garment.py`: 옷을 캐릭터에 입혀. 크기 맞춤, 몸에 닿는 곳 정리, 단추·지퍼 같은 부속, 스킨 가중치까지 한 번에 해.
- `build_wardrobe.py`: 옷 원본을 패턴에서 다시 만들어. 옷 모양을 고쳤을 때만 써.
- `garments.py`: 옷 패턴과 원단. `garment_kit.py`, `realcloth.py`: 위 두 도구가 쓰는 부품.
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
# 크기 조절: --size grandma_vest:chest=1.05,body_len=.98   저장된 치수 쓰기: --use-saved
# 원본 다시 만들기 (조끼만)
blender -b promo/models/extra_grandma.blend -P promo/tools/wardrobe/build_wardrobe.py -- promo/cast/wardrobe.blend grandma_vest
```

지킬 것:
- 몸판에는 위팔 가중치를 주지 않아. 어깨 끈에만 쇄골 가중치를 조금 줘(`cloth_weights`). 팔을 들 때 옷이 풍선처럼 부푸는 걸 막는 규칙이야.
- 옷에 가려지는 피부는 몸의 `Tuck under clothes`, `Hide skin under clothes` 모디파이어가 렌더에서만 숨겨. 긴 바지 밑의 다리 피부와 상의 밑의 바지 윗부분도 렌더에서 숨겨. 뷰포트에서는 피부가 옷 밖으로 보일 수 있어. 몸 메시와 정점 순서는 그대로야.
- 조끼의 `Arm up l/r` 셰이프 키는 팔을 들면 조끼를 살짝 올려. 드라이버가 팔꿈치와 골반 사이의 거리로 움직여.
- `grandma_*`는 `Extra_grandma`, `grandpa_fleece`·`hiking_pants`·`trek_shoes`는 `Extra_grandpa` 몸에 맞춰 만든 옷이야. 다른 몸에 입히면 팔 든 자세와 앉은 자세를 스틸로 꼭 확인해.
