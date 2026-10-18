# 확정 경로 패키지 (Route Package) — v4.2

운전자와 보조자가 **같은 TMAP 경로**로 달리기 위한 파일 규격과 흐름입니다.
TMAP은 탐색할 때마다 경로가 달라질 수 있으므로, 보조자가 한 번 탐색·확인한 경로를 **확정(잠금)** 하고
그 파일을 두 휴대폰이 함께 씁니다.

## 경로를 고르는 순서 (단일 원본)

| 순서 | 출처 | TMAP 호출 |
|------|------|-----------|
| 1 | **활성 확정 패키지** (`nav3-route-package`, Android `files/route_package.json`) | 없음 |
| 2 | `routes.json` 고정경로 (`fixedRoutes`) | 없음 |
| 3 | 둘 다 없을 때만 TMAP 실시간 탐색 (기존 방식) | 있음 |

웹앱 `routeFor(legId)`, Android `RouteCatalog.withPackage()`가 같은 순서를 씁니다.
확정된 구간은 경로 적용·GPS 이탈·다음 구간 200 m 미리보기·자동 전환 어디서도 TMAP을 다시 부르지 않습니다.
경로를 벗어나면 이탈만 알리고 확정 경로를 유지합니다.

## 흐름

1. **⚙️ → 📌 주행 경로 관리** (주행 준비 단계, ⏸ 상태에서만 변경 가능)
2. **➕ 지금 시나리오 추가** — 확정 묶음에 시나리오를 순서대로 넣습니다 (같은 지역, 여러 시나리오 가능 → 그 순서로 이어서 주행)
3. **🔎 TMAP 으로 전체 탐색** — 구간마다 후보를 받습니다. 앞 구간 후보의 끝 방향을 다음 구간 출발 방향(angle)으로 보냅니다.
   - 구간마다 **보기**: 지도에 고정경로(회색)·TMAP 후보(주황)·우회 구간(빨강) 표시
   - 상태 줄: 우회 n곳·m, 고정경로 누락 m, 필수 통과 지점(고정 경유점) 통과 수
   - **탐색**: 그 구간만 다시 탐색 / **고정**: 후보를 버리고 고정경로 사용
4. **🔒 경로 확정** — 요약 확인 후 패키지 생성 → 활성화 → 가상 시나리오 **"📌 확정 vN"** (`<지역>-P`)으로 이동
5. **📤 내보내기** — `route_<지역코드>_<packageId>_v<버전>.json`. 앱에서는 다운로드/수집경로에 저장 후 공유 창(카카오톡 등)
6. 운전자 휴대폰: **📂 파일에서 불러오기** → 미리보기(지역·시나리오·구간 수·총거리·확정 시각·버전·패키지 ID·만료·**검증 코드**) → **이 경로로 주행**
7. 두 휴대폰 헤더의 **📌 vN AB12-CD34** 검증 코드가 같으면 같은 경로 데이터입니다 (GPS·진행률·음성 상태는 기기마다 다를 수 있음).
8. 바꾸려면 **✏️ 새 버전 만들기** → 다시 탐색·확정 → `routeVersion` +1, 같은 `packageId`, `parentHash` = 이전 해시.

## 파일 규격 (schemaVersion 1)

```jsonc
{
  "format": "nav-app-route-package",
  "schemaVersion": 1,
  "canonicalization": "nav-app-c14n-v1",
  "coordOrder": "lat,lng",              // 모든 좌표는 [위도, 경도]
  "packageId": "rp-20261015-xxxxxxxxxx", // 같은 계열(버전)은 같은 ID
  "routeVersion": 1,
  "parentHash": null,                    // 새 버전이면 이전 버전의 sha256
  "region": "강남", "regionCode": "gangnam",
  "title": "강남 · ㄹ자 그리드 → 링",
  "createdAt": "…Z", "lockedAt": "…Z", "expiresAt": "…Z",
  "source": "tmap" | "fixed" | "mixed",
  "app": "v4.2.0", "lockedBy": "토레스 2호차",   // 사람 이름은 넣지 않는다
  "legs": [{
    "sequence": 0,                       // 0부터 연속
    "scenarioKey": "강남-a", "scenarioName": "ㄹ자 그리드",
    "legId": "GN-L-BASE-01",             // routes.json 구간 ID — 패키지 안에서 유일
    "start": {"name": "…", "lat": 37.5147, "lng": 127.005},
    "end":   {"name": "…", "lat": 37.5248, "lng": 127.0608},
    "road": "…",
    "waypoints": [[lat, lng], …],        // 필수 통과 지점 (경유 순서)
    "source": "tmap" | "fixed",
    "fetchedAt": "…Z" | null,            // TMAP 탐색 시각
    "request": {                          // TMAP 요청 조건 (tmap 만) — appKey 등 비밀정보 없음
      "endpoint": "tmap/routes?version=1", "searchOption": "0", "trafficInfo": "Y",
      "reqCoordType": "WGS84GEO", "carType": null, "passList": [[lat, lng]],
      "angle": 87, "directionOption": 1, "speedKmh": 30
    } | null,
    "route": {                            // routes.json fixedRoutes 와 같은 꼴
      "coords": [[lat, lng], …],          // 소수 6자리
      "steps": [{"lat", "lng", "turnType", "road", "desc", "atMeters"}],
      "totalM": 7432, "totalSec": 840
    }
  }],
  "integrity": {"algorithm": "SHA-256", "sha256": "<64자리 16진수>"}
}
```

- `steps` 의 표시 문구·아이콘·음성 여부는 저장하지 않고 받는 쪽이 `turnType`·`desc`로 다시 정합니다 (웹·Android 같은 표).
- TMAP 원본 응답 전체는 저장하지 않습니다. 안내에 필요한 좌표·안내 지점·거리·시간·요청 조건·탐색 시각만 남깁니다.

### 무결성 (nav-app-c14n-v1)

`integrity`를 뺀 객체를 아래 규칙으로 직렬화해 UTF-8 SHA-256:

- 객체 키를 UTF-16 코드 단위 순으로 정렬, 공백 없음 (값이 undefined 인 키는 뺌)
- **숫자는 모두 `round(x × 10⁶)`의 정수 문자열** — 언어마다 다른 소수 표기를 피합니다 (좌표 소수 6자리까지 반영)
- 문자열은 `JSON.stringify`와 같은 이스케이프, 배열은 순서 그대로, `null`/`true`/`false` 그대로

웹앱 `c14n`·`sha256Hex`(순수 JS — http WebView 에서도 동작)와 Android `RouteC14n`이 같은 값을 냅니다
(`tests/fixtures/route_package_sample.json`을 두 쪽 테스트가 함께 검증).

### 받는 쪽 검사 (웹 `validateRoutePackage`, Android `RoutePackage.parse`)

| 검사 | 거부 조건 |
|------|-----------|
| 크기 | 5 MB 초과 (파일을 읽기 전에도 확인) |
| 형식 | JSON 아님 · `format`/`schemaVersion` 다름 · 필수 필드 누락 · 구간 0개/200개 초과 · sequence 불연속 · legId 중복 |
| 좌표 | `[위도, 경도]`가 대한민국 범위(위도 33~39.5, 경도 124~132) 밖 — 순서가 뒤바뀐 좌표도 여기서 걸림 · 구간 좌표 2~20,000개 밖 |
| 안내 지점 | turnType 정수 0~999 아님 · atMeters 음수 · 문자열 300자 초과 |
| 비밀정보 | 어디든 `appKey`·`apiKey`·`token`·`secret`·`password`·`authorization`·`cookie` 같은 키 |
| 무결성 | `integrity.sha256` 불일치 |
| 기한 | 만든 시각이 10분 넘게 미래 · TMAP 구간의 `expiresAt` 이 가장 이른 `fetchedAt` + 24시간 초과 · 지금 ≥ `expiresAt` |

파일 내용은 데이터로만 읽습니다(`JSON.parse`, 화면에는 `esc()`로만 표시). 실행되는 부분이 없습니다.

### 같은 패키지를 다시 받을 때

| 경우 | 동작 |
|------|------|
| 같은 packageId·버전·해시 | "이미 사용 중" — 바꾸지 않음 |
| 같은 packageId·버전, 다른 해시 | 거부 (손상·위조 의심) |
| 같은 packageId 의 낮은 버전 | 확인 후 교체 |
| 다른 확정 경로가 활성 | 확인 후 교체 |

## 기한·약관 (중요)

- TMAP에서 받은 경로는 **탐색 시각부터 24시간** 뒤 만료됩니다 (`TMAP_ROUTE_RETENTION_MS`, Android `TMAP_RETENTION_MS`).
  만료된 패키지는 가져오기·주행 시작을 막고, 앱을 열 때·주행하지 않을 때 자동으로 지웁니다. 다시 확정해도 원래 탐색 시각 기준이라 늘어나지 않습니다.
- 고정경로로만 만든 패키지는 공유 기한 7일 (`FIXED_PKG_RETENTION_MS`).
- 주행기록(엑셀)·구역 오전/오후 주행 현황은 경로 원본과 따로 저장되므로 경로가 만료돼도 남습니다.
- ⚠️ 24시간 기준은 요청 사항을 따른 것이며, **SK open API 약관 원문은 이번 작업에서 확인하지 못했습니다.**
  약관에 다른 기한이 있으면 위 상수 두 곳만 바꾸면 됩니다.
  또한 `routes.json`의 강남 `fixedRoutes`도 원래 TMAP 응답에서 만든 좌표를 계속 보관하는 것이므로 같은 약관 검토 대상입니다.

## 파일 공유 (서버 없음)

서버가 없으므로 **파일로만** 주고받습니다. QR 링크·짧은 코드·업로드 같은 서버 기능은 코드와 화면에서 뺐습니다.

| 단계 | 보조자 휴대폰 | 운전자 휴대폰 |
|------|---------------|---------------|
| 1 | 📌 주행 경로 관리 → 🔒 확정 → **📤 내보내기** | — |
| 2 | 앱: 다운로드/수집경로에 저장 + **공유 창** (카카오톡·Quick Share·메일 …) · 브라우저: 파일 공유(Web Share), 안 되면 내려받기 | — |
| 3 | — | 받은 파일을 **탭해서 열기** 또는 **공유 → 수집경로 Auto** → 앱이 열리며 미리보기 (입장 전이면 입장 후) |
| 4 | — | 미리보기의 **검증 코드**를 보조자 화면과 맞춰 보고 **이 경로로 주행** |
| 대안 | — | 📌 주행 경로 관리 → 📂 파일에서 불러오기 (파일 형식 제한 없음, 내용은 검사) |

- 앱은 `application/json`·`text/json`·`application/octet-stream` 파일의 '열기'(VIEW)와 '공유'(SEND)를 받습니다 (`content://` 만, 5 MB 제한).
  앱이 켜져 있으면 같은 화면으로 받습니다(`singleTask` + `onNewIntent`) — 입장이 풀리거나 웹앱이 두 개가 되지 않습니다.
- 공유 창에는 ClipData 와 읽기 권한을 함께 넘기고, 본문 글은 넣지 않습니다(메신저가 파일 대신 글만 보내는 일을 막음).
- 메신저가 파일 앞에 BOM 을 붙여도 읽습니다(해시는 내용으로 계산하므로 같은 검증 코드).
- 가져온 경로는 기기에 저장되므로(웹 `nav3-route-package`, Android `files/route_package.json`) 그 뒤에는 인터넷이 없어도 유지됩니다.
  인터넷 없이 앱을 열어 TMAP 지도를 못 불러와도 확정·고정경로로 회전 카드·진행률·음성 안내는 동작합니다(지도 선은 안 보임).

## QR 로 경로 전체를 옮길 수 있는가 — 검토 결과: 하지 않음

실측(routes.json 강남 시나리오):

| | 강남-a (12구간, 좌표 1,597개) | 강남-c (10구간, 1,505개) |
|---|---|---|
| 패키지 JSON | 45 KB | 42 KB |
| 압축(deflate) | 12 KB | 9 KB |
| 좌표 차분 인코딩 + 안내 지점 | 약 9 KB | 약 8 KB |
| QR 최대 용량(버전 40, 2,953 B) 기준 | **4~5장** | **3~4장** |
| 휴대폰 화면에서 무난히 읽히는 밀도(약 0.5~1 KB) 기준 | **10~25장** | **8~20장** |

- 한 시나리오에도 QR 여러 장을 차례로 찍거나(또는 움직이는 QR) 해야 하고, 웹앱(WebView)에 카메라 권한·QR 해독 라이브러리·조각 재조립이 필요합니다.
- 카카오톡·Quick Share 파일 한 번 보내기보다 느리고 실패 지점이 많아 **구현하지 않았습니다.**
- 같은 경로인지 확인하는 용도는 화면의 검증 코드(8자리)를 눈으로 맞추는 것으로 충분합니다.
