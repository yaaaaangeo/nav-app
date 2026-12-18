# 카카오 SDK 주행 정보와 현재 기록 상태

설치된 Android UI SDK 1.12.7을 기준으로 확인했다. 제공 여부는 실제 도로, 수신 조건, 카카오 데이터와 서비스 설정에 따라 달라진다. 모든 도로에서 모든 값을 받을 수 있다는 뜻은 아니다.

| 항목 | 기록되는 내용 | 확인 상태 |
|---|---|---|
| 주행 위치 | Android GPS의 위치·시각·속도·방향·정확도·고도·모의 여부, 카카오 원본·매칭 GPS | 모의주행에서 카카오 GPS 확인, 실제 주행 미검증 |
| 최초 경로 | 좌표, 총거리·소요시간·요금·탐색 옵션 | 좌표 모의주행 확인, 상세 속성 추가 |
| 경로 변경 | 경로 변경 사유·시각·좌표, 이탈·유지·오류 이벤트 | 경로 갱신 수신 확인, 실제 경로 변경 미검증 |
| 회전 안내 | 현재·다음 안내 지점, 방향 코드·방면·각도 | 현재 안내 모의주행 확인 |
| 차선 | 방향·추천·강조·버스차로·포켓차로·시설물·색상 코드 | 모의주행에서 차선 정보 수신 확인 |
| 안전운행 | 안전정보 유형·위치·통과 여부, 단속 제한속도, 가변속도 여부, 구간 평균속도 등 제공된 속성 | 모의주행에서 안전정보와 단속 속도 값 수신 확인 |
| 안전 구간 | 안전구간 종류와 시작·끝 위치 | 콜백 연결, 수신 여부는 주행마다 다름 |
| 도로 이벤트 | 제목·내용·종류·위치·유효 시간 | 콜백 연결, 시험 중 수신 여부 미확인 |
| 버스전용차로 | 적용 구간, 사용 가능 여부·시간 | 콜백 연결, 세부 수신 확인 필요 |
| 고속도로·하이패스 | 주변 분기·휴게소와 하이패스 위치·차로 정보 | 콜백 연결, 실제 수신 확인 필요 |
| 음성 안내 | 음성 시작·종료, 안내 코드·거리 코드·대상 객체 | 모의주행에서 시작·종료 수신 확인; 음성 파일 자체는 저장하지 않음 |
| C-ITS | SDK가 제공하는 신호·사고·긴급 정보 | 콜백 연결, 시험에서 수신되지 않아 미검증 |

SDK 위치 객체의 원 좌표는 KATEC이며 `coordinateSystem`으로 구분한다. 실제 주행 결과·재부팅 복구·Drive 및 Route Viewer 연동은 별도 검증이 필요하다. UI 이미지·음성 바이너리는 기록하지 않는다. SDK 내부 전용 API와 모든 종류의 외부 데이터가 연결됐다는 의미는 아니다.

자료: [안전 운행](https://developers.kakaomobility.com/reference/android-ref-kotlin/class-KNGuidance.html), [단속 카메라](https://developers.kakaomobility.com/reference/android-ref-kotlin/class-KNSafety_Camera.html), [차선](https://developers.kakaomobility.com/reference/android-ref-kotlin/class-KNLane_LaneInfo), [경로 상태 콜백](https://developers.kakaomobility.com/reference/android-ui-ref-kotlin/interface-KNGuidance_GuideStateDelegate.html).
