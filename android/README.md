# 수집경로 Auto — Android Auto 앱 (v4.0.0)

데이터 수집 현장용 Android 앱입니다. **휴대폰 화면은 배포된 웹앱(`../index.html`)을 그대로**, **차량 화면(Android Auto)은 네이티브로**
지도·수집 경로·회전 안내를 보여 주고, 주행기록 엑셀을 **구글 드라이브**에 올립니다.

- 대상은 **Android Auto**(휴대폰 앱을 차량 화면에 투사하는 방식)입니다. Android Automotive OS와 Apple CarPlay는 다루지 않습니다.
- 차량 화면은 Android for Cars App Library의 `CarAppService`를 **내비게이션 카테고리**로 선언하고, `NavigationTemplate` + 지도 `Surface`에 그립니다.
  Android Auto 차량 화면에는 WebView를 띄울 수 없어서, 차량 화면만 네이티브입니다. 휴대폰 화면은 WebView입니다.

## 단계별로 한 것

| 단계 | 내용 |
|---|---|
| 1단계 | routes.json 시나리오·구간·고정경로, 휴대폰에서 고른 구간·현재 위치를 차량 화면에 표시, 휴대폰 GPS 1초 (포그라운드 서비스) |
| 2단계 | 진행률·남은 거리, 경로 이탈, 자동 구간 전환, 마지막 구간 완료, 진행 상태 보존 |
| 3단계 | 다음 회전(RoutingInfo), 한국어 음성 안내, 안내 시작·종료(NavigationManager), 계기판 Trip |
| 4단계 | **휴대폰 화면 = 배포된 웹앱** (WebView + 앱 연결 `NavApp`) |
| **5단계 (v4.0.0)** | **차량 화면 정리**(브이월드 지도, 🐑 입장 대기, 왼쪽 위 회전 카드, 휴대폰에서 고른 시나리오 바로 표시), **구글 드라이브 업로드**, 화면 꺼짐 대응 |

| 아직 하지 않는 것 |
|---|
| 판교·시흥 등 고정경로 없는 구간과 휴대폰에서 고친 경로의 차량 화면 표시 |
| 자유주행 구역 차량 안내 (휴대폰 화면에서 진행) |
| 이탈 후 재탐색, TMAP 연결 구간 요청, 차로 안내·교차로 그림 |
| Play 배포 서명·내부 테스트 트랙 등록 |

## 진행률과 자동 구간 전환 (2단계)

코드: `app/src/main/kotlin/com/navapp/auto/nav/` — Android 클래스를 쓰지 않아 GPS 재생 단위 테스트로 확인합니다.
임계값과 판정 근거는 모두 `NavThresholds.kt` 한 파일에 있습니다.

### 진행률 (ProgressTracker)
- GPS 위치를 고정경로 선분에 수직으로 대응시켜, 경로를 따라 **이동한 거리·남은 거리·진행률**을 냅니다.
- **이전 진행 위치 주변에서만** 찾습니다. 뒤로 40m, 앞으로는 60m에 마지막 대응 이후 1초마다 30m씩 넓힙니다.
  교차로·왕복·순환 경로에서 멀리 떨어진 같은 자리로 진행률이 점프하지 않습니다.
- **진행 방향은 믿을 수 있을 때만** 씁니다. 속도가 2m/s(≈7km/h) 이상이고 방향값이 있으면, 진행 방향과 75° 넘게 어긋난 선분(반대 차로·교차 도로)은 빼고 찾습니다.
  정차 중이거나 방향을 모르면 방향 조건 없이, **예상 위치에 가장 가까운 후보**를 고릅니다.
- 진행률을 움직이지 않는 측위
  - 5초보다 오래된 측위
  - 정확도가 40m보다 나쁜 측위
  - 위치 튐: 직전 유효 측위에서 180km/h로도 설명이 안 되는 이동
- 경로 이탈: 경로에서 50m 넘게 떨어진 측위가 3번 이어지면 이탈로 봅니다. 이탈 중에는 진행률을 멈추고, 30m 이내 측위가 2번 이어지면 복귀합니다.

### 구간 완료와 다음 구간 (LegCompletion · DriveController)
- 아래를 **모두** 만족하는 유효 측위가 **3번 연달아** 나와야 완료합니다. 도착점에 가까워진 것만으로는 완료하지 않습니다.
  1. 경로 이탈이 아님
  2. 경로를 따라 남은 거리 ≤ 50m
  3. 경로와의 거리 ≤ 30m
  4. 이 구간에서 실제로 진행한 거리 ≥ max(100m, 구간 길이의 50%) — 웹앱의 자동 전환 조건과 같은 비율
- 같은 구간은 한 번만 완료합니다. 새 구간은 진행 거리 0부터 다시 세므로, 연달아 건너뛰지 않습니다.
- 완료되면 다음 구간의 고정경로를 준비해 넘어갑니다. 마지막 구간이면 "모든 구간 완료"를 표시합니다.
- 다음 구간에 고정경로가 없으면 **넘어가지 않고** 실패를 표시합니다. 직선 연결을 안내 경로로 쓰지 않습니다.
- 다음 구간 준비 결과는 요청 번호로 확인합니다. 그 사이 휴대폰에서 다른 구간을 골랐거나 새 요청이 나갔으면, 늦게 온 결과는 버립니다.
- 다음 구간 요청에는 웹앱 `legTransitionStart`와 같은 규칙으로 만든 출발 방향(`StartHint`)이 실립니다.
  지금은 고정경로만 쓰므로 TMAP 요청이 없어 이 값은 쓰이지 않고, 나중에 TMAP 연결 구간을 붙일 때 그대로 씁니다.
- 자유주행 구역(섹터)은 고정경로가 없어 이 완료 조건을 쓰지 않습니다. 이 앱에서는 아직 고를 수도 없습니다.

### 진행 상태 보존
진행 상태는 앱 프로세스 안(`AppState`)에 있어, Android Auto 연결이 끊겼다 다시 붙거나 휴대폰 화면을 오가도 그대로입니다.
앱이 종료돼도 12시간 안이면 저장된 진행 위치 주변(±300m)에서 다시 잡아 이어 갑니다. 진행 거리와 완료 여부도 함께 저장합니다.

### 주행 재생 (디버그 빌드 전용)
휴대폰 화면 "현재 선택"의 **주행 재생 40km/h** 버튼을 누르면, 고른 구간을 따라 1초마다 측위를 만들어 넣습니다.
재생 중에는 실제 GPS를 진행 판정에 쓰지 않습니다. 구간이 끝나면 다음 구간 처음부터 이어서 재생합니다.
DHU를 켜 두고 누르면 차량 화면에서 진행률과 자동 전환을 볼 수 있습니다. 배포 빌드에는 나타나지 않습니다.

## 휴대폰 화면 = 웹앱 (4단계)

휴대폰 화면은 **배포된 웹앱을 그대로 띄웁니다** (`phone/WebActivity.kt`). 지역·시나리오·구간 선택, 설정, 로그인,
주행기록·엑셀, GNSS 예상 구역, 자유주행 구역, 경로 수정이 웹앱과 같습니다. 차량 화면은 지금처럼 Android Auto 전용입니다.

| 빌드 | 띄우는 주소 |
|---|---|
| 배포 빌드 | `https://yaaaaangeo.github.io/nav-app/` (실사용) — GitHub Pages가 내보내는 브랜치의 웹앱 |
| 디버그 빌드 | `https://yaaaaangeo.github.io/nav-app-tmapv3-test/` 주소로 열되, **페이지는 APK에 넣은 저장소 `index.html`·`routes.json`·`gnss_zones.json`·`hd_roads.json`** 을 보여 줌 (배포 전 웹앱 시험용. 주소가 같아 TMAP 키가 그대로 동작) |

- 디버그 빌드에서 배포된 웹앱을 그대로 열려면 `--ez remoteWeb true` 를 붙입니다.
- **배포 빌드는 Pages의 웹앱이 Ver.4여야** 앱 연결(차량 화면 연동·Android 기록 저장소)이 동작합니다. Ver.3 웹앱이면 휴대폰 화면만 보입니다.

디버그 빌드는 `adb shell am start -n com.navapp.auto/.phone.WebActivity --es webUrl <주소>`로 띄우는 주소를 바꿀 수 있습니다.
PC에서 시험할 때는 `python -m http.server 8000` → `adb reverse tcp:8000 tcp:8000` → `--es webUrl http://localhost:8000/` 순서로 합니다.
이때 디버그 빌드만 localhost의 http 접속을 허용합니다.

웹앱은 앱 안에서 열리면(`window.NavApp`이 있으면) **앱 연결 모드**로 돕니다. 브라우저에서는 지금과 똑같습니다.
규약은 `index.html`의 "Android 앱 연결" 주석에 있습니다.

| 기능 | 앱 안에서 맡는 쪽 |
|---|---|
| 휴대폰 GPS | Android가 받아 웹에 넘김 (`onFix`) — GPS는 하나만 씀 |
| 자동 구간 전환 | Android가 판정하고 웹 화면이 따라감 (`onLegAdvanced`) |
| 회전·구간·이탈 음성 | Android (웹 음성은 끔 — 이중 음성 방지) |
| GNSS·구역 알림 음성 | 웹이 Android 음성으로 요청 (`speak`) |
| 구간 선택·▶ 시작/일시정지·🔊 | 웹 버튼 → Android (`select`·`play`·`voice`). 차량 쪽에서 바뀌면 웹으로 (`onGuidance`·`onVoice`) |
| 입장할 때 상태 | 휴대폰 화면이 주인 — Android가 웹의 재생·음성 상태에 맞춤 |
| 주행기록 엑셀 | Android가 휴대폰 `다운로드/수집경로`에 저장하고 **구글 드라이브에 올림** (공유 창 없음, 5단계) |
| 설정·routes.json 내보내기 | Android가 `다운로드/수집경로`에 저장하고 공유 창을 띄움 |
| 화면 꺼짐 방지 | Android (`FLAG_KEEP_SCREEN_ON`). 화면이 꺼져도 웹앱이 멈추지 않게 렌더러 우선순위를 고정 (5단계) |
| 경로 데이터 | Android가 같은 배포 주소의 `routes.json`을 앱을 열 때마다 받음 |

웹앱 설정 메뉴(⚙️)의 **📱 앱 상태**에서 Android 쪽 상태(음성 준비, 위치, 경로 데이터, 디버그 주행 재생)를 볼 수 있습니다.

**알려진 한계**
- **1초 주행기록:** 기록 행은 웹(WebView)이 만들고, 저장은 **Android 파일**(`phone/TripLogStore.kt`, `files/trip_log.jsonl`)에 합니다.
  - 휴대폰 화면이 꺼지면 WebView 렌더러가 얼어 버리던 것은 `setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, false)`로 막았습니다.
  - 그래도 페이지가 **5분 넘게 가려지면 WebView의 IndexedDB가 멈춥니다** (실측: 화면을 끈 지 5분 19초 뒤부터 저장 중단, 화면을 켜면 밀린 행이 한꺼번에 들어감).
    JS는 계속 돌기 때문에, 저장만 Android로 옮겼습니다. 웹은 `NavApp.logAppend(json)` 등을 동기로 부릅니다.
  - 고친 뒤 실측: 화면을 끄고 7분 — 1초 기록 끊김 없음(최대 간격 1.5초), 화면을 끈 채 엑셀 → 드라이브 업로드·리셋 성공.
  - 앱을 완전히 닫으면(최근 앱에서 밀어 끄기) 기록도 멈춥니다.
- **자유주행 구역:** 차량 화면에서는 안내하지 않고 "휴대폰 화면에서 진행하세요"를 표시합니다.
- **판교·시흥과 휴대폰에서 고친 경로:** 웹앱이 휴대폰에 저장한 경로 수정과 고정경로가 없는 구간(판교·시흥)은 차량 화면에 표시되지 않습니다.

## 차량 화면 (5단계)

코드: `car/RouteMapScreen.kt`(템플릿·버튼), `car/VWorldCarMap.kt`(브이월드 지도), `car/MapSurfaceRenderer.kt`(대체 지도),
`car/SheepScene.kt`·`car/SheepView.kt`(입장 대기 화면), `car/CarMap.kt`(두 지도의 공통 인터페이스).

- **조작은 휴대폰에서만.** 차량 화면에는 회색 상태 상자·도착 예정 패널·지도 버튼(+, −, 이동)을 두지 않습니다. 연동은 즉시입니다.
- **입장 전 (`AppState.session == null`)** — 검은 화면에 🐑 8마리가 0.65초 간격으로 톡 튀어나오며 말풍선으로 한 글자씩
  "안 전 · 운 전 · 하 세 요 !"를 말합니다. 문장이 완성되면 다시 그리지 않고 그대로 기다립니다. 웹앱을 열 때마다(입장할 때마다) 처음부터 나옵니다.
  휴대폰 앱 상태 화면의 "입장 화면 미리보기"로 볼 수 있습니다.
- **시나리오 연동** — 휴대폰에서 시나리오를 고르면(`select`) `AppState.viewScenario`가 바뀌고, 차량 지도는 그 시나리오의 구간 전체와
  자유주행 구역을 화면에 맞춰 보여 줍니다. 구간을 고르면 그 구간 경로(지나간 길 회색·남은 길 파랑)·출발·도착·현재 위치를 그립니다.
- **다음 구간 미리보기 (v4.1)** — 지금 구간의 경로를 따라 남은 거리가 200 m(`NavThresholds.NEXT_PREVIEW_REMAIN_M`) 이하가 되면
  다음 구간 전체를 보라색으로 지금 구간 아래에 함께 그립니다(`DriveController.previewLeg`). 경로 위에서 위치가 확실할 때만 정하고,
  한 번 뜨면 그 구간이 끝날 때까지 유지합니다(GPS 흔들림에 깜빡이지 않음). 완료되면 미리보던 구간이 활성 구간이 되고 지난 구간은 사라집니다.
  같은 시나리오의 바로 다음 구간만, 고정경로가 있을 때만 그립니다(직선 연결 없음). **안내 중(▶)에는 같은 시나리오의 다른 구간을 숨기고**
  지금 구간 + 미리보기만 보여 줍니다(안내 전에는 예전처럼 시나리오 전체를 옅게).
- **자동 전환과 화면** — 자동 구간 전환(`AppState.lastChangeAutomatic`)에서는 보던 방식·배율을 그대로 둡니다(경로 전체 맞춤으로 튀지 않음).
- **차량 화면 조작** — 호스트가 넘겨주는 끌기(`onScroll`)·확대/축소(`onScale`)만 있습니다(Car App Library 에 회전 제스처는 없음).
  손으로 조작하면 진행 중인 카메라 이동을 멈추고 3초 동안 따라가기 카메라가 지도를 옮기지 않으며, 손으로 맞춘 배율을 유지합니다
  (예전엔 측위마다 배율을 16 아래로 못 내려가게 당겨 손 축소와 싸웠습니다). ⌖ 버튼·안내 시작 때 다시 맞춥니다.
- **왼쪽 위 회전 카드** — `RoutingInfo`. 입장했고 고른 구간의 경로 위에 있을 때만 띄웁니다(▶ 시작 전에는 미리보기, 안내 중에는 다음 회전).
  템플릿은 보이는 내용(회전 번호·거리 50 m 단위)이 바뀔 때만, 최소 2초 간격으로 새로 만듭니다 — 호스트의 템플릿 갱신 제한 대응.
- **버튼 2개** — `NavigationTemplate`은 상단 버튼이 최소 1개 있어야 만들어집니다(라이브러리 규칙). 만지지 않으면 호스트가 몇 초 뒤 숨깁니다.
  - 오른쪽 위 `ic_my_location` : 경로 전체 ↔ 내 위치 따라가기
  - 오른쪽 아래 `ic_upload` (map action strip) : 주행기록 엑셀 → 구글 드라이브. 결과는 `CarToast`로 표시
- **브이월드 지도 (`VWorldCarMap`)** — MapLibre Native 13.6.1을 `VirtualDisplay` + `Presentation`으로 차량 Surface에 그립니다.
  - 타일: `https://api.vworld.kr/req/wmts/1.0.0/{키}/{Base|midnight}/{z}/{y}/{x}.png` — 낮은 `Base`, 밤(차량 야간 모드)은 `midnight`
  - 레이어: 자유주행 구역 · 같은 시나리오의 다른 구간 · 지나간 길 · 남은 길 · 출발/도착 핀 · 현재 위치
  - 출처 "배경지도 © 국토교통부 브이월드"를 화면에 표시
  - 키는 `local.properties`의 `vworld.key` (BuildConfig `VWORLD_KEY`). **키가 없거나 지도를 띄우지 못하면** `MapSurfaceRenderer`
    (`hd_roads.json` 도로선 Canvas 그림)로 자동으로 바꿔 끼웁니다.
- **엑셀 → 드라이브 버튼 흐름** — 차량 버튼 → `AppState.requestExcelUpload()` → 휴대폰 `WebActivity`가 웹앱의 `downloadTodayLog()`를 부름
  → 웹앱이 엑셀을 만들어 `save`로 넘김 → 저장 + `DriveUploader` → 결과를 `AppState.carMessage()`로 차량 화면에 알림.
  입장 전이면 "휴대폰에서 먼저 입장해 주세요", 휴대폰 앱이 닫혀 있으면 "휴대폰에서 앱을 열어 주세요"를 띄웁니다.

## 구글 드라이브 업로드 (5단계)

코드: `phone/DriveUploader.kt`(구글 권한), `phone/DriveApi.kt`(Drive REST v3 — Android 의존 없음), `phone/WebActivity.kt`의 `onSave`.

| 단계 | 내용 |
|---|---|
| 권한 | Google Play services `AuthorizationClient` (`play-services-auth` 22.0.0), scope `drive.file`, 계정은 `local.properties`의 `drive.account` (BuildConfig `DRIVE_ACCOUNT`) |
| 처음 한 번 | 허용 창(`startIntentSenderForResult`, 요청 코드 31)을 휴대폰에 띄움 — 차량 화면에는 띄울 수 없음. 화면이 꺼져 있으면 켤 때 보임 |
| 폴더 | 드라이브 루트의 `Torres` → `vehicleFolder("토레스 2호차") = "2호차"`. 없으면 만듦. 차량을 모르면 올리지 않음 |
| 파일 | multipart 업로드로 새 파일. 같은 이름이 있으면 `이름 (2).xlsx` … **덮어쓰지 않음** |
| 확인 | 올린 파일을 `files.get`으로 다시 읽어 폴더·휴지통 여부·`size`·`md5Checksum`이 휴대폰 바이트와 같아야 성공 |
| 리셋 | 성공일 때만 Android가 `TripLogStore.deleteUpTo(upTo)`로 엑셀에 넣은 마지막 기록 `_id`까지만 지우고, 웹앱에 `onUploaded`로 화면 갱신을 알림 |
| 기록 0건 | 업로드하지 않고 "주행기록 0건 — GPS가 아직 안 잡혀 …"를 휴대폰·차량 화면에 표시 (실내에서는 GPS가 안 잡힘) |
| 순서 | 업로드는 단일 스레드에서 하나씩 (버튼을 연달아 눌러도 폴더가 두 개 생기지 않음) |

Google Cloud 설정(프로젝트·OAuth 동의 화면·Android 클라이언트·비용)은 [루트 README › Google Cloud](../README.md#google-cloud--주행기록-드라이브-업로드)에 있습니다.

- **배포 빌드 주의:** Android OAuth 클라이언트는 서명 키의 SHA-1로 앱을 알아봅니다. 지금 등록된 것은 **디버그 키**
  (`A4:2D:79:3A:…:9A:0D`, `./gradlew signingReport`로 확인)뿐이므로, Play 배포용 키를 만들면 그 SHA-1로 클라이언트를 하나 더 만들어야 합니다.
  등록되지 않은 서명이면 허용 단계에서 `ApiException 8 UNREGISTERED_ON_API_CONSOLE`가 납니다.
- **시험 (디버그 빌드):** `adb shell am start -n com.navapp.auto/.phone.WebActivity --ez driveTest true` 로 열고 입장하면,
  이름 앞에 `시험_`을 붙여 한 번 올리고 **기록은 지우지 않습니다.** 로그는 `adb logcat -s DriveUploader WebActivity`.
- **주행 재생으로 시험 (디버그 빌드):** `adb shell am start -n com.navapp.auto/.phone.WebActivity --ez replay true` 로 열고 입장하면,
  고른 구간을 따라 40km/h 측위를 1초마다 넣습니다(실제 GPS처럼 Android → 웹). 실내에서 기록·업로드를 시험할 때 씁니다. 시험 기록은 지우세요.
- **단위 테스트:** `DriveApiTest` — JDK `HttpServer`로 만든 가짜 드라이브 서버에 붙여 폴더 생성·재사용, 1~4호차, 덮어쓰지 않기,
  3MB 바이너리, MD5 손상·401 오류를 확인합니다. `TripLogStoreTest` — 순서, 다시 읽기, 부분 리셋, 잘린 줄 복구, 하루치 86,400행.

## 다음 회전·음성 안내·안내 시작/종료 (3단계)

코드: `nav/TurnSteps.kt`(회전 데이터·매핑), `nav/TurnGuide.kt`(다음 회전), `nav/Guidance.kt`(음성 규칙·안내 상태),
`car/CarNavigation.kt`(NavigationManager), `car/GuidanceUi.kt`(RoutingInfo·Trip), `voice/SpeechOutput.kt`(TTS).

### 회전 데이터
- `routes.json` `fixedRoutes[].steps`를 읽습니다. 항목은 `turnType`, `lat`·`lng`, `road`, `label`, `desc`, `atMeters`입니다. 고정경로 42개 구간에 293개 지점이 있습니다.
- **거리 기준 확인:** 지점 좌표를 경로에 투영한 거리와 `atMeters`의 차이가 최대 0.7m입니다. 따라서 `ProgressTracker.progressM`과 같은 기준입니다.
- 같은 곳을 두 번 지나는 경로에서 `atMeters`가 앞 지점보다 작게 저장된 곳이 3건 있습니다. 앞 지점 이후에서 좌표를 다시 대응시켜 바로잡습니다.
- 회전 데이터가 없는 구간은 회전 안내 없이 진행합니다. 회전 안내를 지어내지 않습니다.

### TMAP turnType → Android Auto 회전 종류
근거는 TMAP 공식 기본 코드표(11~19)와, 이 저장소 데이터의 TMAP 안내 문구(desc), 그리고 실제 경로 꺾임 각도입니다.
Android 회전 종류는 각도 기준(약간 10~45°, 보통 45~135°, 급 135~175°)을 따릅니다.

| turnType | 표시·음성 | Android Auto |
|---|---|---|
| 12 / 13 | 좌회전 / 우회전 | TURN_NORMAL_LEFT / RIGHT |
| 14 | 유턴 | U_TURN_LEFT (우측 통행) |
| 16·17 / 18·19 | 8·10시 방향 좌회전 / 2·4시 방향 우회전 | TURN_NORMAL_LEFT / RIGHT |
| 101·111 / 102·112 | 오른쪽 / 왼쪽 (도시)고속도로 입구 | ON_RAMP_SLIGHT_RIGHT / LEFT |
| 104·114 / 105·115 | 오른쪽 / 왼쪽 (도시)고속도로 출구 | OFF_RAMP_SLIGHT_RIGHT / LEFT |
| 103·113 / 106·116 | 전방 입구 / 출구 | 실제 꺾인 쪽의 램프 (곧으면 STRAIGHT) |
| 117 / 118 · 43 / 44 | 오른쪽 / 왼쪽 방향 (분기점) | KEEP_RIGHT / KEEP_LEFT |
| 119 · 120 · 121 · 123 · 124 | 지하차도 진입 · 고가도로 진입 · 터널 진입 · 지하차도 옆길 · 고가도로 옆길 | 실제 경로 각도로 정함 |
| 131~142 | n시 방향 | 시계 방향을 각도로 바꿔 일반 회전 |
| 201 | 마지막 구간: "목적지" / 중간 구간: "구간 끝" | DESTINATION |
| 0·203(도착지 건너편)·1~7·11(단순 직진)·200·184~189 · 122(교량)·150·151(쉼터)·191~194(주의 구간)·211~218(횡단보도)·233 | 안내하지 않음 | — |
| 그 밖 | desc의 동작 문구만 표시, 음성 없음 | UNKNOWN (직진으로 바꾸지 않음) |

> v4.1: 웹앱 `TURN_TYPE`·`NOT_A_TURN`을 이 표와 같게 고쳤습니다 (예전 웹앱은 18 을 "11시 방향 좌회전", 123 을 "지하차도 진입"으로,
> 117·118 을 "계속 진행"으로 표시). `tests/turn_guidance.test.js`가 두 표를 비교합니다.

### 다음 회전과 음성 규칙
- **지난 회전 판정:** 경로 위 진행이 확실할 때(ON_ROUTE)만, 회전 지점을 15m 지나면 지난 회전으로 봅니다. 지난 회전 수는 늘기만 하므로 GPS가 흔들려도 지난 회전이 다시 나타나지 않습니다.
- **위치가 불확실할 때:** 경로 위치 미확정, 이탈, GPS 끊김·튐 상태에서는 회전 카드와 회전 음성을 내지 않고 상태 문구만 보여 줍니다.
- **음성 단계:** 500·200·100·50m 각 단계는 한 번만 말합니다(웹앱 규칙). 40m 안이면 "곧"이라고 말합니다.
- **늦은 측위:** 여러 단계를 한 번에 지나쳤으면 가장 가까운 단계 하나만 말합니다. 실제 거리가 그 단계보다 20% 넘게 짧으면 실제 거리로 말하고, 그 거리에서 15m 안쪽의 단계도 말한 것으로 칩니다.
- **가까운 연속 회전:** 다음 회전이 100m 안에 이어지면 ", 이어서 …"를 한 번 붙입니다.
- **음성 대상 (v4.1):** 화면 카드는 바로 앞 안내 지점을 보여 주지만, 음성은 그 지점부터 처음 나오는 '음성 안내 지점'을 봅니다(`TurnGuide.voiceView`).
  뜻을 모르는 코드(음성 없음)가 실제 회전 바로 앞에 있으면 그 회전의 500·200·100m 음성이 막히던 것을 막습니다.
- **구간 전환:** "구간 완료. 이어서 …" 또는 "구간 완료. 다음 구간, ○○까지 안내합니다". 마지막 구간은 "목적지에 도착했습니다. 모든 구간을 완료했습니다" 후 안내를 끝냅니다.
- **경로 이탈:** 대기 중인 음성을 멈추고 "경로를 벗어났습니다"를 한 번만 말합니다.
- **반복 방지:** 말한 기록은 저장됩니다. 차량 재연결, 앱 재시작, 안내 재시작에도 같은 안내를 반복하지 않습니다.
- **음성 출력:** `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`로 말합니다. 말하는 동안만 오디오 포커스(`GAIN_TRANSIENT_MAY_DUCK`)를 잡고, 새 안내는 대기 중인 옛 안내를 지웁니다.
- **음성을 낼 수 없을 때:** 한국어 TTS 데이터가 없거나 엔진이 실패하면 말하지 않고 휴대폰 화면에 상태를 표시합니다. 음성은 휴대폰과 차량 버튼으로 끄고 켤 수 있습니다.

### 안내 시작·종료
- **시작:** 휴대폰 "안내 시작" 또는 차량 "안내 시작" → `NavigationManager.navigationStarted()`
- **종료:** 휴대폰·차량 "안내 종료" → `navigationEnded()`. 마지막 구간을 완료해도 자동 종료됩니다.
- **호스트 중지 요청**(도착 예정 패널의 ✕, 다른 내비가 안내 시작): `onStopNavigation` → 안내 종료.
- **차량 연결 해제와 구분:** 연결이 끊길 때도 라이브러리가 `onStopNavigation`을 부르므로, 세션이 끝나는 중이면 연결 해제로 보고 안내 상태를 유지합니다. 다시 연결되면 조용히 `navigationStarted()`만 다시 알립니다.
- **테스트용 자동 주행:** `onAutoDriveEnabled` → 안내 중이면 고른 경로를 따라 측위를 만듭니다(시속 50km).
  ```bash
  adb shell dumpsys activity service com.navapp.auto/.car.NavCarAppService AUTO_DRIVE
  ```
- **계기판·HUD 정보:** 위치가 확실할 때 `updateTrip`(다음 회전 + 구간 끝 도착 예정)을 2초 간격으로 보냅니다. 도착 예정은 TMAP 예상 시간(totalSec)을 남은 비율로 나눈 값이며, 실시간 교통은 반영하지 않습니다.

## 지도와 경로 — 무엇을 쓰는가

### 경로 API와 지도 렌더링은 별개입니다
- **경로**: TMAP 자동차 경로안내 API는 웹앱에서만 씁니다. 이 앱은 경로 API를 **전혀 호출하지 않습니다**.
  차량 화면의 선은 `routes.json`의 `fixedRoutes[구간ID].coords`를 점 하나 바꾸지 않고 그대로 그린 것입니다.
  단위 테스트로 점 개수와 값이 같은지 확인합니다.
- **지도 렌더링 (5단계부터)**: MapLibre Native + **브이월드 배경지도 타일**(국토교통부 공간정보 오픈플랫폼, 무료 인증키)을 씁니다.
  키가 없거나 실패하면 1단계 방식(Android Auto `Surface`에 Canvas로 `hd_roads.json` 도로선을 직접 그림)으로 돌아갑니다.

### 지도 SDK 검토 (2026-10 기준, 공식 문서 확인)

| 후보 | Android Auto Surface | 라이선스·비용·키 | 판단 |
|---|---|---|---|
| **MapLibre Native + 브이월드 WMTS** | VirtualDisplay+Presentation (공식 지도 그리기 방식 중 하나, 브이월드 타일 수신 확인) | 라이브러리 BSD, 브이월드 인증키 무료 (출처 표시) | **5단계 채택** |
| Canvas 직접 그리기 + hd_roads.json | 공식 방식 (`Surface.lockCanvas`) | 없음 (자체 데이터) | 1단계 방식 — 지금은 브이월드 실패 시 대체용. 배경은 도로선뿐, 강남 일대만 |
| Google Maps SDK for Android (`MapView`) | Android Auto 차량 화면 지원 문서 없음 | API 키, 사용량 과금 | 제외 |
| Google Navigation SDK (`NavigationViewForAuto`) | 지원 | Navigation SDK 사용 승인, 과금. 자체 경로탐색이 중심 | 고정경로를 그대로 쓰려는 목적과 맞지 않아 제외 |
| Mapbox Maps + Android Auto Extension (`MapboxCarMap`) | 지원 | 액세스 토큰. 약관상 **차량용 앱은 개발·시험 단계부터 별도 상용 라이선스 필요**(영업 문의) | 라이선스 확보 전에는 사용 불가 |
| TMAP 지도 SDK | Android Auto Surface 지원 여부를 공개 문서에서 확인하지 못함 | SK open API 키·약관 | SK open API에 차량 화면 사용 가능 여부를 문의한 뒤 재검토 |
| MapLibre Native + 타일 | VirtualDisplay+Presentation 방식으로 가능 (직접 검증 필요) | 라이브러리는 BSD. **타일은 별도** — OSM 공용 타일 서버는 앱 대량 사용 금지 | 타일 공급처(자체 서버 등)가 정해지면 후보 |

TMAP 키는 차량 화면에서 쓸 수 없고(웹 도메인 제한·Android Auto 미지원), 네이버 지도는 Android Auto Surface 공식 지원을 확인하지 못해 브이월드를 골랐습니다.

### 고정경로가 없는 구간
현재 `routes.json`에서 **고정경로 좌표가 있는 것은 강남 4개 시나리오의 42개 구간뿐**입니다.

| 구분 | 앱 동작 |
|---|---|
| 강남 a~d (42구간) | 표시 가능 |
| 판교·시흥 경로 시나리오 | 출발·도착 좌표(와 일부 경유점)만 있음 → **"고정경로 없음"으로 표시하고 선택할 수 없음**. 직선이나 경유점 연결선으로 경로를 지어내지 않음 |
| 자유주행 구역(섹터) | 이번 단계에서는 표시하지 않음 |
| 고정경로 끝이 구간 출발·도착과 150m 넘게 어긋남 | 웹앱에서 출발·도착을 고친 구간일 수 있어 표시하지 않음 ("끝점 불일치") |

이 구간들을 표시하려면 실제 주행 경로 좌표를 `fixedRoutes`에 넣어야 합니다. 권장 절차:
1. 웹앱에서 해당 구간의 TMAP 경로를 받아 지도에서 사람이 확인합니다.
2. 확인한 좌표를 `fixedRoutes`로 저장해 `routes.json`에 커밋합니다.

현재 웹앱의 "경로 내보내기"는 **이미 있는 fixedRoutes만** 내보냅니다. 화면에 받은 TMAP 경로를 fixedRoutes로 고정하는 기능은 아직 없으며,
다음 단계 작업 후보입니다. Android 앱이 TMAP을 직접 불러 경로를 만드는 방식은 쓰지 않습니다.

## routes.json 전달 방식 (1단계)

휴대폰 웹앱과 Android 앱은 저장소를 자동으로 공유하지 않습니다.

1. **빌드 포함본 (기본)** — 빌드할 때 저장소 루트의 `routes.json`·`hd_roads.json`·`gnss_zones.json`·`index.html`을 APK `assets`로 복사합니다
   (`app/build.gradle.kts`의 `copyRouteData`). 파일이 바뀌면 **다시 빌드하고 설치**해야 반영됩니다.
2. **휴대폰에서 가져오기** — 앱 화면의 "routes.json 가져오기"로 파일을 고르면, 내용을 검사한 뒤 앱 내부 저장소에 복사해 1번보다 먼저 씁니다.
   "빌드 포함본으로 되돌리기"로 되돌릴 수 있습니다.

**웹앱에서 기기에 저장한 경로 수정(localStorage)은 이 앱에 자동으로 반영되지 않습니다.**
반영하려면 웹앱 ⚙️ ▸ "경로 내보내기 (routes.json)"로 파일을 만들고, 휴대폰에 옮겨 2번으로 가져와야 합니다.
이때 출발·도착을 고친 구간은 고정경로와 끝점이 맞지 않아 "끝점 불일치"로 표시되지 않을 수 있습니다.

## 개발 환경

| 항목 | 버전 |
|---|---|
| Android Studio | Android Gradle Plugin 9.4를 지원하는 최신 안정판 |
| JDK | 17 (Android Studio 내장 JBR을 써도 됨) |
| Android Gradle Plugin | 9.4.1 (Kotlin 내장 — `org.jetbrains.kotlin.android` 플러그인을 붙이지 않음) |
| Gradle | 9.8.0 (wrapper 포함) |
| compileSdk / targetSdk | 36 — Google Play는 2026-08-31부터 신규·업데이트 앱에 API 36 이상을 요구 |
| minSdk | 26 |
| SDK 패키지 | Android SDK Platform 36, Build-Tools 36.0.0, Platform-Tools, **Android Auto Desktop Head Unit Emulator** |
| 라이브러리 | `androidx.car.app:app` · `app-projected` 1.7.0, MapLibre Android 13.6.1, `play-services-auth` 22.0.0 |
| 앱 버전 | versionName 4.0.0 / versionCode 4 |

Android Studio에서 `android/` 폴더를 열면 됩니다. 저장소 루트가 아니라 **`android/` 폴더**를 열어야 합니다.
명령줄에서는 `local.properties`(git 제외)에 아래를 적고 실행합니다.

```properties
sdk.dir=C\:/Users/<사용자>/AppData/Local/Android/Sdk
vworld.key=<브이월드 인증키>                      # 없으면 차량 화면은 도로선 그림
drive.account=for.2026.data.collection@gmail.com  # 주행기록을 올릴 구글 계정
```

```bash
cd android
./gradlew assembleDebug           # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest       # 단위 테스트 (실제 ../routes.json 사용)
./gradlew lintDebug
```

## 휴대폰에 설치

1. 갤럭시에서 개발자 옵션과 USB 디버깅을 켭니다 (설정 ▸ 휴대전화 정보 ▸ 소프트웨어 정보 ▸ 빌드번호 7번 탭).
2. USB로 연결한 뒤 설치합니다.
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. 앱 "수집경로 Auto"를 열어 **위치 권한 허용** → 시나리오 → 구간을 고릅니다.

## DHU(Desktop Head Unit)로 차량 화면 테스트

> 간단히: 휴대폰에서 헤드 유닛 서버를 켜고 USB로 연결한 뒤 `android/run-dhu.bat`을 더블클릭하면
> SDK 위치를 찾아 `adb forward tcp:5277 tcp:5277`과 DHU 실행까지 해 줍니다. 아래는 수동 절차입니다.

1. Android Studio ▸ SDK Manager ▸ SDK Tools ▸ **Android Auto Desktop Head Unit Emulator**를 설치합니다
   (`<SDK>/extras/google/auto/`).
2. 휴대폰에서 Android Auto 개발자 모드를 켭니다. 갤럭시는 설정 ▸ 연결된 기기 ▸ Android Auto ▸ 맨 아래 **버전**을 10번 탭합니다.
3. Android Auto 설정 오른쪽 위 ⋮ ▸ **헤드 유닛 서버 시작**을 누릅니다. Android 10 이상은 Play 스토어 로그인과 Android Auto 최신 버전이 필요합니다.
4. PC에서 실행합니다.
   ```bash
   adb forward tcp:5277 tcp:5277
   cd <SDK>/extras/google/auto
   desktop-head-unit.exe
   ```
5. DHU 화면의 앱 목록에서 "수집경로 Auto"를 엽니다. 디버그 빌드는 모든 호스트를 허용합니다.
6. 확인할 것
   - 휴대폰에서 구간을 고르면 차량 화면에 경로 전체가 맞춰져 표시되는지
   - ⊕ ⊖, 끌기(PAN), 내 위치 따라가기, "경로 전체" 버튼이 동작하는지
   - 위치 표시: 실제 GPS를 쓰거나, 개발자 옵션의 **모의 위치 앱**으로 좌표를 흘려 확인합니다
   - 어두운 테마: DHU 메뉴의 Day/Night 전환으로 확인합니다

화면이 비어 있으면 DHU를 닫고 헤드 유닛 서버를 다시 시작한 뒤, 휴대폰에 뜨는 권한 창을 허용하고 다시 실행합니다.

## 실제 차량 테스트 — Google Play 내부 테스트 필요

공식 문서(Test Android apps for cars)에 따르면, 실제 차량에서는 Google Play 같은 신뢰할 수 있는 출처에서 설치한 앱만 실행됩니다.
Android Auto 개발자 설정의 "알 수 없는 출처" 허용은 미디어·메시지·주차 앱에만 적용되며,
**Car App Library 앱에는 적용되지 않습니다**. 따라서 `adb install`한 APK는 DHU에서는 되지만 실제 차량 화면에는 나오지 않습니다.

절차:
1. Google Play Console 개발자 계정을 만듭니다.
2. 앱을 만들고, 배포 서명 키를 설정한 뒤 **App Bundle(AAB)**을 만듭니다 (`./gradlew bundleRelease` + 서명).
3. Play Console ▸ 고급 설정 ▸ 폼 팩터 ▸ **Android Auto 추가**.
4. **내부 테스트** 트랙 또는 **내부 앱 공유**에 올립니다. 이 두 경로는 Android Auto 폼 팩터 심사가 없습니다
   (비공개·프로덕션 트랙은 차량 앱 품질 가이드라인 심사를 받습니다).
5. 테스터 이메일을 등록하고, 테스트 참여 링크로 갤럭시에 Play에서 설치합니다.
6. 차량에 연결해 Android Auto 앱 목록에서 실행합니다.

프로덕션 배포 전에 내비게이션 앱 품질 요구사항을 채워야 합니다. 예를 들면 길안내 인텐트 처리(NF-6),
`onAutoDriveEnabled` 시뮬레이션, 내비게이션 시작·종료(`navigationStarted`/`navigationEnded`), 턴 안내 등입니다.
이번 단계에서는 구현하지 않았습니다.

## 구조

```
android/
├── app/build.gradle.kts            # routes.json·hd_roads.json·gnss_zones.json·index.html → assets 복사 (copyRouteData), 키(BuildConfig)
└── app/src/main/
    ├── AndroidManifest.xml         # NAVIGATION 카테고리, NAVIGATION_TEMPLATES, ACCESS_SURFACE, 위치 FGS
    ├── res/xml/automotive_app_desc.xml
    ├── res/values/hosts_allowlist.xml   # 배포 빌드가 허용하는 호스트 (Android Auto 등)
    └── kotlin/com/navapp/auto/
        ├── AppState.kt             # 휴대폰·차량 화면 공유 상태 (선택 구간, 위치, 진행 상태 저장, 주행 재생)
        ├── nav/NavThresholds.kt    # 진행률·완료 임계값 (판정 근거)
        ├── nav/RouteGeometry.kt    # 누적 거리, 선분 방향, 점 → 경로 대응
        ├── nav/ProgressTracker.kt  # 진행률, 이탈, GPS 품질 판정
        ├── nav/LegCompletion.kt    # 구간 완료 판정
        ├── nav/NextLeg.kt          # 다음 구간 준비, 출발 방향(StartHint)
        ├── nav/DriveController.kt  # 완료 → 다음 구간 전환, 늦은 응답 무시
        ├── nav/TurnSteps.kt        # 회전 데이터 정리, TMAP turnType → 회전 종류
        ├── nav/TurnGuide.kt        # 다음 회전 (지난 회전 재등장 방지)
        ├── nav/Guidance.kt         # 음성 안내 규칙, 안내 시작·종료 상태
        ├── voice/SpeechOutput.kt   # 한국어 TTS, 오디오 포커스
        ├── car/CarNavigation.kt    # NavigationManager (시작·종료, 중지 요청, 자동 주행, Trip)
        ├── car/GuidanceUi.kt       # Maneuver·Step·RoutingInfo·TravelEstimate
        ├── data/RouteCatalog.kt    # routes.json 해석, 구간별 표시 가능 여부
        ├── data/RoadNetwork.kt     # hd_roads.json 배경 도로
        ├── data/RouteRepository.kt # 빌드 포함본 / 가져온 파일
        ├── location/LocationService.kt  # 휴대폰 GPS 포그라운드 서비스
        ├── car/NavCarAppService.kt # CarAppService · Session
        ├── car/RouteMapScreen.kt   # NavigationTemplate (회전 카드, 버튼 2개, 차량 알림)
        ├── car/CarMap.kt           # 차량 지도 공통 인터페이스
        ├── car/VWorldCarMap.kt     # MapLibre + 브이월드 배경지도 (VirtualDisplay + Presentation)
        ├── car/MapSurfaceRenderer.kt    # 대체 지도: Surface 에 도로선·경로·위치 Canvas 그리기
        ├── car/MapViewport.kt      # 화면↔위경도 변환
        ├── car/SheepScene.kt       # 입장 대기 🐑 그림 (안 전 운 전 하 세 요 !)
        ├── car/SheepView.kt        # 브이월드 지도 위에 덮는 입장 대기 View
        ├── phone/WebActivity.kt    # 휴대폰 첫 화면: 웹앱 + 앱 연결(NavApp), 저장·드라이브 업로드
        ├── phone/DriveUploader.kt  # 구글 권한 (drive.file) → DriveApi
        ├── phone/DriveApi.kt       # Drive REST v3: Torres/<n호차> 폴더, 업로드, 크기·MD5 확인
        ├── phone/TripLogStore.kt   # 앱 안 주행기록 저장소 (웹 IndexedDB 대신, 화면이 꺼져도 동작)
        ├── phone/FileSaver.kt      # 웹앱 파일 내보내기 → 다운로드 폴더 + 공유
        └── phone/MainActivity.kt   # 앱 상태 화면 (음성·위치·경로 데이터, 디버그 주행 재생)
```

## 참고 문서
- Android for Cars App Library: https://developer.android.com/training/cars/apps
- 내비게이션 앱: https://developer.android.com/training/cars/apps/navigation
- 지도 그리기 (Surface): https://developer.android.com/training/cars/apps/library/draw-maps
- 라이브러리 버전: https://developer.android.com/jetpack/androidx/releases/car-app
- DHU: https://developer.android.com/training/cars/testing/dhu
- 차량 앱 테스트 (실제 차량, 알 수 없는 출처): https://developer.android.com/training/cars/testing
- 배포 (Play 폼 팩터, 심사): https://developer.android.com/training/cars/distribute
- Play 대상 API 요구사항: https://developer.android.com/google/play/requirements/target-sdk
- Mapbox 가격·약관(차량 사용): https://www.mapbox.com/pricing · https://www.mapbox.com/legal/tos
- Google Navigation SDK for Android Auto: https://developers.google.com/maps/documentation/navigation/android-sdk/android-auto
- 브이월드 오픈API (WMTS): https://www.vworld.kr/dev/v4dv_wmtsguide_s001.do
- MapLibre Native Android: https://maplibre.org/maplibre-native/android/api/
- Google Drive API (drive.file): https://developers.google.com/drive/api/guides/api-specific-auth
- Android 권한 부여 (AuthorizationClient): https://developer.android.com/identity/authorization
