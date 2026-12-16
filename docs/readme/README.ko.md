<div align="center">

<img src="../images/jiumi-icon.png" alt="Jiumi 아이콘" width="80" />

# Jiumi 揪咪

앱이 포그라운드와 백그라운드에서 무엇을 하는지 확인하고, 유지, 제한, 비활성화 또는 제거를 결정하세요.
<br>루트 권한이나 컴퓨터가 필요하지 않습니다. 기록은 휴대전화에 저장됩니다.

**[APK 다운로드](https://github.com/libai4hao/Jiumi/releases/latest)** · [사용 가이드](https://jiumi.ybblab.com/en/download/) · [공식 웹사이트](https://jiumi.ybblab.com/en/)

<sub>Android 11 이상 · ARM64 · APK 약 6 MB · <a href="../../LICENSE">Apache 2.0</a></sub>

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · **한국어** · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · [हिन्दी](README.hi.md) · [Bahasa Indonesia](README.id.md) · [Português (Brasil)](README.pt-BR.md) · [Русский](README.ru.md)

</div>

> **이 저장소는 개인 빌드입니다.** [ybblab/Jiumi](https://github.com/ybblab/Jiumi)의 개인 포크이며, APK는 별도로 생성한 자체 인증서로 서명합니다. 패키지 이름은 공식 버전과 같지만 서명 키가 달라 두 빌드를 서로 덮어 설치하거나 업데이트할 수 없습니다. 위의 “APK 다운로드” 링크는 [이 저장소의 릴리스](https://github.com/libai4hao/Jiumi/releases/latest)로 연결되며, 업스트림 프로젝트의 공식 릴리스는 [ybblab/Jiumi Releases](https://github.com/ybblab/Jiumi/releases/latest)에 있습니다.

> 이 페이지는 영어판을 번역한 것입니다.

## 앱 둘러보기

<p align="center">
  <a href="../images/monitor.en.png"><img src="../images/monitor.en.png" width="196" alt="30일 활동과 히트맵" /></a>&nbsp;
  <a href="../images/monitor-week.en.png"><img src="../images/monitor-week.en.png" width="196" alt="7일 추이와 히트맵" /></a>&nbsp;
  <a href="../images/by-app.en.png"><img src="../images/by-app.en.png" width="196" alt="접근 횟수와 백그라운드 활동에 따른 앱 순위" /></a>&nbsp;
  <a href="../images/app-detail.en.png"><img src="../images/app-detail.en.png" width="196" alt="앱의 30일 활동 곡선" /></a>
</p>

<p align="center">
  <a href="../images/timeline.en.png"><img src="../images/timeline.en.png" width="196" alt="앱 활동 타임라인" /></a>&nbsp;
  <a href="../images/by-type.en.png"><img src="../images/by-type.en.png" width="196" alt="유형별로 묶은 활동" /></a>&nbsp;
  <a href="../images/apps.en.png"><img src="../images/apps.en.png" width="196" alt="출처별로 묶은 앱 목록" /></a>&nbsp;
  <a href="../images/connection.en.png"><img src="../images/connection.en.png" width="196" alt="네 가지 시작 방법: 무선 디버깅, 네트워크 디버깅, Shizuku, 루트" /></a>
</p>

<p align="center"><sub>화면은 모두 예시 데이터입니다. 앱과 주소는 가상입니다. 이미지를 누르면 확대됩니다.</sub></p>

## 기능

### 활동 파악

| 기능 | 할 수 있는 일 |
| --- | --- |
| 활동 개요 | **이번 세션, 오늘, 7일 또는 30일**의 합계, 추이, 평균, 최고치, 백그라운드 횟수를 봅니다. 곡선을 누르거나 밀어 특정 시간대를 확인할 수 있습니다. 모니터링과 기록이 모두 없는 구간은 **No records**로 표시됩니다. |
| 주의가 필요한 활동 | **히트맵**으로 눈에 띄는 날짜와 시간을 찾고, 백그라운드 데이터 전송, 백그라운드 민감 행위, 짧은 시간 안의 반복 읽기, 거부된 뒤에도 이어지는 반복 시도를 확인할 수 있습니다. |
| 앱별 순위 | 전체 또는 백그라운드 접근 횟수로 가장 활발한 앱을 찾고 접근한 데이터를 비교합니다. 시스템의 일상적인 작업은 따로 접어 둡니다. |
| 앱 상세 정보 | 같은 곡선으로 앱 하나의 추이를 봅니다. 데이터 종류를 누르면 곡선과 타임라인에 해당 종류만 표시됩니다. 앱 프로필에는 휴대폰이 그 앱에 대해 보고하는 내용이 표시됩니다. |
| 활동 기록 | 위치, 클립보드, 기기 식별자 등 **12개 그룹의 56가지 접근 유형**을 확인할 수 있습니다. 시간, 앱 또는 유형별로 기록을 보고 백그라운드 활동만 골라 볼 수 있습니다. |
| 네트워크 활동 | 앱별 연결 주소와 확인 가능한 트래픽 측정값을 볼 수 있습니다. 도메인 기록을 켜면 연결에 대응하는 도메인도 표시됩니다. |
| 시스템 기록 | 앱의 상세 화면에서 Android가 보존하는 권한 접근 기록과 누적 횟수를 볼 수 있습니다. 모니터링을 시작하기 전의 일부 활동도 포함됩니다. |
| 앱 프로필 | 앱 상세 화면에서 휴대폰이 그 앱에 대해 보고하는 내용을 볼 수 있습니다. 버전과 SDK 수준, APK 크기와 분할, 평문 HTTP와 디버그 가능 여부, 공유 사용자 ID, 서명 인증서 지문(탭하여 복사), 같은 UID 또는 같은 서명자를 공유하는 앱, 아키텍처별 네이티브 라이브러리, 선언된 네 가지 구성 요소입니다. 휴대폰이 보고하는 내용만 표시하며, 긴 목록은 처음 20개를 먼저 보여 줍니다. |
| 백그라운드 제한 | 앱 상세 화면에서 앱이 지금 실행 중인지 확인하고 필요하면 강제 중지할 수 있습니다. 시스템의 제한됨(Restricted) 대기 버킷에 넣거나 해제하고, 배터리 예외를 취소하거나 복구합니다. 모든 변경은 먼저 확인을 받고, 변경 후 시스템에서 상태를 다시 읽습니다. 여기서 해제할 수 있는 것은 Jiumi가 설정한 제한뿐입니다. |
| 앱 순서 | Settings › App management › App order에서 이름순으로, 또는 각 그룹 안에서 설치·비활성화·제거 시각순으로(최신순 또는 오래된순) 정렬할 수 있습니다. 시각을 알 수 없는 앱은 맨 뒤에 표시됩니다. |
| 앱 하나 내보내기 | 앱 상세 화면에서 그 앱의 기록을 내보냅니다. Settings › Logs › Export logs와 같은 구성의 압축 파일에 `summary.md`(기간 합계 표로, 데이터 종류별 표와 프로세스 시작 이유 표 포함)와 `app/profile.json`(휴대폰이 앱에 대해 보고하는 내용)이 더해집니다. |

### 모니터링과 기록

| 기능 | 할 수 있는 일 |
| --- | --- |
| 모니터링 허용 목록 | **Settings › Monitoring › Monitoring allowlist**에서 모니터링하지 않을 앱을 선택합니다. 새 기록은 만들지 않고 기존 기록은 숨깁니다. 목록에서 빼면 다시 표시되지만 제외 기간의 활동은 복구되지 않습니다. |
| 알림 | 모니터링 중에는 경과 시간과 중지 버튼이 있는 알림이 표시됩니다. **Settings › Notifications**에서 끌 수 있습니다. 중지할 때는 먼저 모니터가 끝나기를 기다리며, 30초 안에 확인되지 않으면 카드가 이유를 밝히고 **End anyway**를 제시합니다. **Show summary**를 켜면 앱 이름 없이 **세션의 접근 횟수와 백그라운드 횟수**를 보여 줍니다. **Attention alerts**를 켜면 새로 주의가 필요한 항목이 발견됐을 때, 한 세션에서 같은 앱의 같은 항목에 대해 한 번 알립니다. 도메인 기록을 켜면 “Recording domains” 알림이 따로 표시되며, 그 알림에서 기록을 중지할 수 있습니다. 여기 스위치는 이 알림에 적용되지 않습니다. |
| 기록 내보내기 | **Settings › Logs › Export logs**에서 선택한 기간의 기록을 ZIP 파일로 저장할 수 있습니다. 기록 한 건씩, 모니터링 세션별 자료, 원본 테이블, 그리고 프로세스 시작 이유 요약이 담긴 `summary.md`가 들어갑니다. |

## 앱 관리

앱은 설치 출처별로 분류됩니다. 앱의 상세 화면에서 활동을 확인한 뒤 변경할지 결정할 수 있습니다. 앱 관리 작업은 사용자가 시작합니다. 변경 후 Jiumi는 Android에서 상태를 다시 읽어 적용 여부를 확인합니다. Android가 작업을 거부하면 이유를 표시합니다.

<p align="center">
  <a href="../images/app-disable.en.png"><img src="../images/app-disable.en.png" width="250" alt="앱 비활성화 확인 화면을 보여 주는 웹사이트 데모" /></a>&nbsp;
  <a href="../images/app-delete.en.png"><img src="../images/app-delete.en.png" width="250" alt="앱 제거 확인과 백업 안내를 보여 주는 웹사이트 데모" /></a>&nbsp;
  <a href="../images/app-restore.en.png"><img src="../images/app-restore.en.png" width="250" alt="제거한 앱의 복원 및 백업 삭제 옵션을 보여 주는 웹사이트 데모" /></a>
</p>

| 작업 | 동작 |
| --- | --- |
| 권한 | 앱 상세 화면의 **Permissions**에서 권한을 하나씩 켜거나 끌 수 있습니다. **Manageable permissions** 스위치를 끄면 모든 권한을 한 번에 끌 수 있습니다. 스위치를 다시 켜면 Jiumi가 껐던 권한만 복원됩니다. 시스템이 잠근 권한은 읽기 전용으로 표시됩니다. 시스템이 다른 권한과 함께 부여하는 권한(정확한 위치를 주면 대략적인 위치도 부여됨)은 ‘Granted through its group’으로 표시되며, 그 행의 스위치는 명시적으로 부여된 부분만 바꿉니다. 아래 System switches의 스위치는 앱의 작업을 하나씩 끄거나 다시 켭니다. 일부 시스템은 shell이 이 작업을 바꾸지 못하게 하며, 이때 스위치는 끌 수 없었다고 알려 줍니다. |
| 권한 개요 | Settings › App management › Permission overview에서 권한 그룹별로 이 휴대폰의 앱이 어떤 권한을 선언했고 그중 몇 개가 허용되었는지 볼 수 있습니다. 읽기 전용이며, 권한을 바꾸려면 앱을 열어 그 앱의 페이지에서 변경합니다. |
| 특수 접근 | Settings › App management › Special access에서는 다른 앱 위에 표시, 시스템 설정 변경, 모든 파일 접근, 사용 정보 접근의 네 항목에 대해 명시적으로 설정된 앱을 보여 줍니다. 허용된 앱은 하나씩 나열하고, 거부되거나 무시된 앱은 개수만 셉니다. 읽기 전용이며 이 항목은 시스템 설정에서만 바꿀 수 있습니다. 휴대전화가 보고하지 않는 항목은 따로 표시합니다. |
| 변경한 항목 | Settings › App management › Changes made here에는 Jiumi가 변경하고 시스템에서 다시 읽어도 여전히 적용 중인 항목이 한 줄씩 표시됩니다. 끈 권한, 끈 특수 접근, 제한됨으로 설정한 대기 버킷, 취소한 배터리 예외이며 Restore로 원래대로 되돌릴 수 있습니다. 네트워크 규칙은 Network access에서 되돌립니다. |
| 네트워크 접근 | 지원되는 기기에서는 VPN 슬롯을 사용하지 않고 Android 자체 방화벽으로 개별 앱의 네트워크 접근을 차단하거나 복원할 수 있습니다. 앱이 다른 앱과 UID를 공유하거나, 다른 도구가 규칙을 설정했거나, 해당 앱에만 영향이 있는지 Jiumi가 확인할 수 없으면 스위치가 잠기고 이유가 표시됩니다. |
| 앱 비활성화 또는 활성화 | 현재 사용자에 대해서만 비활성화하며 앱과 데이터는 보존됩니다. **Apps › Disabled**에서 다시 활성화할 수 있습니다. 비활성화된 앱에는 눈송이 배지가 붙습니다. |
| 다시 활성화됨 | Jiumi가 비활성화한 앱이 다시 활성화된 것을 발견하면 목록과 상세 화면에 **Re-enabled**가 표시됩니다. 타임라인에는 발견 시각이 기록됩니다. **Settings › App management › Disable again when re-enabled**를 켜면 Jiumi가 앱을 다시 비활성화합니다. |
| 직접 설치한 앱 제거 | 확인을 위해 전체 패키지 이름을 입력합니다. Jiumi는 제거 전에 기본 APK와 분할 APK가 있으면 함께 백업합니다. 이후 **Apps › Uninstalled**에서 재설치를 시도할 수 있습니다. 백업에는 패키지 이름, 버전, 서명 인증서, 각 APK의 SHA-256이 기록되고, 복원 시 모두 검사합니다. 이전 Jiumi에서 만든 백업이나 이후 변경된 백업은 설치되지 않습니다. **앱을 제거하면 앱 데이터가 삭제됩니다. 백업에는 설치 파일만 포함됩니다.** |
| 사전 설치 앱 제거 | **Settings › App management**에서 **Allow uninstalling preinstalled apps**를 켜면 지원되는 사전 설치 앱을 현재 사용자에 대해 제거할 수 있습니다. 출고 시 설치본과 앱 데이터는 보존됩니다. **Apps › Uninstalled**에서 복원을 시도할 수 있습니다. 제거한 앱에는 휴지통 배지가 붙습니다. 꺼져 있을 때 **Uninstall**을 누르면 안내와 함께 **App management**로 이동할 수 있습니다. 작업 아래에는 **Uninstall for all users…**도 있습니다. 시스템 설치 관리자로 공유 APK를 삭제하므로 현재 사용자, 업무 프로필, 세컨드 스페이스 사용자가 모두 앱과 데이터를 잃습니다. 이 단계는 기기에서 되돌릴 수 없습니다(백업은 현재 사용자만 포함하므로 되돌릴 수 없고, 시스템 업데이트나 공장 초기화만이 복원할 수 있습니다). 그래서 확인 대화상자는 결과를 명시하고 패키지 이름 입력을 요구합니다. 앱에 업데이트가 있으면 먼저 모든 사용자의 업데이트를 제거해 출고 시 버전으로 되돌린 뒤 삭제할 수도 있습니다. |

**Settings › App management**의 **Runs as**에는 작업을 어떤 사용자 권한으로 실행하는지 표시됩니다. 루트 권한으로 연결하거나 루트 권한으로 시작한 Shizuku를 사용하면 앱 비활성화와 활성화, 사전 설치 앱 제거와 복원을 root 사용자로 실행합니다. 따라서 기기가 shell 사용자에게 변경을 허용하지 않는 시스템 앱도 변경할 수 있습니다. 무선 디버깅이나 네트워크 디버깅을 사용하면 이 작업을 shell 사용자로 실행합니다. 기기가 일부 시스템 앱의 변경을 막으면 Jiumi가 이유를 표시합니다. 직접 설치한 앱은 shell 사용자가 제거하고 복원합니다. 제거는 현재 사용자에게만 적용되므로 업무 프로필이나 세컨드 스페이스에 설치된 동일한 앱은 그대로 유지됩니다.

시스템의 핵심 구성 요소는 기본적으로 보호됩니다. 기기가 의존하는 구성 요소를 변경하면 시스템 기능에 영향을 줄 수 있습니다. Jiumi는 그런 변경을 실행하기 전에 경고를 표시합니다.

## Jiumi는 루트 권한 없이 어떻게 백그라운드 활동을 확인하나요?

앱이 실행되면 Android는 권한 접근 기록, 연결 테이블, 시스템 트레이스, 이벤트 로그를 제공합니다. Jiumi 모니터는 사용 가능한 시스템 신호를 **shell 사용자**로 읽습니다. 앱은 신호를 규칙에 따라 정리하고 휴대전화의 데이터베이스에 저장합니다. 모니터링 과정에서 다른 앱에 코드를 주입하지 않습니다. 앱 비활성화 또는 제거, 권한 해제, 네트워크 접근 차단 등의 작업은 앱 관리에서 사용자가 직접 시작해야 합니다.

<p align="center"><img src="../images/how-it-works.en.png" alt="앱이 Android 시스템 신호를 생성하면 Jiumi 모니터가 shell 사용자로 신호를 읽습니다. 앱은 기록을 정리해 휴대전화에 저장합니다. 선택 기능인 도메인 기록은 로컬 VPN을 통해 DNS 쿼리를 받습니다." width="900" /></p>

| 신호 출처 | Jiumi가 확인할 수 있는 정보 |
| --- | --- |
| 권한 접근 기록 (AppOps) | 어떤 앱이 언제 권한을 사용했는지와 Android가 보존하는 기록입니다. |
| 연결 테이블 | 앱이 어떤 주소에 연결했는지 보여 줍니다. 기본적으로 5초마다 읽습니다. |
| 시스템 트레이스 (Perfetto) | 식별 가능한 시스템 서비스 호출과 시스템이 지원하는 경우의 연결별 트래픽입니다. |
| 이벤트 로그 | 프로세스가 시작된 시각과 Android가 기록한 시작 이유입니다. |

### 네 가지 연결 방법

| 방법 | 적합한 경우 | 최초 설정 | 재시작 후 |
| --- | --- | --- | --- |
| **무선 디버깅** (권장) | 대부분의 휴대전화. 루트와 컴퓨터 불필요 | Wi-Fi에 연결하고 휴대전화에서 페어링 코드를 한 번 입력 | 페어링 유지. Wi-Fi와 무선 디버깅을 켜야 함 |
| **네트워크 디버깅** | ADB 포트가 이미 열린 휴대전화 | 포트를 찾거나 입력하고 필요하면 Android에서 허용. 페어링 코드 불필요 | 휴대전화가 포트를 다시 열어야 함 |
| **Shizuku** | Shizuku를 이미 사용하는 경우 | Shizuku를 시작하고 Jiumi 허용 | Shizuku가 실행 중이어야 함 |
| **루트** | 루팅된 휴대전화 | 루트 관리자에서 Jiumi 허용 | 권한이 유효하면 사용 가능 |

네 방법 모두 모니터를 shell 사용자로 실행합니다. 루트 또는 루트로 시작한 Shizuku를 쓸 때만 위의 앱 관리 작업이 root로 실행됩니다.

> **네트워크 디버깅 보안 안내:** Jiumi는 휴대전화 자체 주소에만 연결하며 포트를 대신 열지 않습니다. 그러나 `adb tcpip` 등으로 연 포트는 보통 같은 네트워크의 다른 기기에서도 접근할 수 있습니다. 신뢰하는 네트워크에서만 사용하고, 알 수 없는 디버깅 요청은 허용하지 말고, 필요 없을 때는 포트를 닫으세요.

**선택 기능인 도메인 기록**은 로컬 VPN으로 DNS 쿼리를 받아 현재 네트워크의 DNS 서버로 그대로 전달합니다. 다른 트래픽은 목적지로 직접 이동합니다. 도메인 기록은 시스템의 VPN 슬롯을 사용합니다. 앱 자체의 암호화 DNS 또는 호스트 이름으로 지정한 비공개 DNS 제공업체를 쓰는 쿼리는 도메인 기록을 거치지 않을 수 있습니다. 켜져 있는 동안에는 알림 창에 “Recording domains” 알림이 계속 표시되며, 그 알림에서 기록을 중지할 수 있습니다. 휴대폰을 다시 시작하거나 Jiumi를 업데이트하면 자동으로 다시 설정됩니다(일부 시스템에서는 ‘자동 실행’에서 Jiumi를 허용해야 합니다). VPN 권한이 취소되었거나 다른 앱이 VPN 자리를 차지하고 있으면 설정되지 않습니다.

## 다운로드 및 모니터링 시작

1. Android 11 이상을 사용하는 ARM64 휴대전화에서 [GitHub Releases](https://github.com/libai4hao/Jiumi/releases/latest)의 APK를 다운로드해 설치합니다.
2. Jiumi를 처음 열 때 시작 방법을 선택합니다. 권장 방법인 무선 디버깅을 쓰려면 Wi-Fi에 연결하고 설정 안내에 따라 알림을 허용하고 개발자 옵션을 켭니다. Android가 표시하는 6자리 페어링 코드를 Jiumi 알림에 입력합니다. 알림에서 입력할 수 없다면 3단계에서 “Can’t type in the notification?”를 눌러 화면 분할, 작은 창 또는 빠른 설정 타일에서 코드를 입력합니다. ADB 포트가 이미 열려 있다면 네트워크 디버깅도 선택할 수 있습니다.
3. **Monitor** 화면에서 **Start monitoring**을 누릅니다. 모니터링 중에는 상시 알림이 표시됩니다. 알림이나 앱에서 모니터링을 중지할 수 있습니다.

<p align="center">
  <a href="../images/pairing-split.en.png"><img src="../images/pairing-split.en.png" width="196" alt="다른 페어링 방법: 화면 분할 또는 작은 창" /></a>&nbsp;
  <a href="../images/pairing-tile.en.png"><img src="../images/pairing-tile.en.png" width="196" alt="다른 페어링 방법: 빠른 설정 타일" /></a>
</p>

휴대전화가 재시작되거나 Jiumi가 업데이트되거나 디버깅 서비스가 중단되면, 선택한 연결을 사용할 수 있을 때 Jiumi가 같은 세션을 이어 가려고 시도하며, 앱으로 돌아올 때 다시 시도합니다. 카드에 **Monitoring interrupted**가 표시되면 연결을 복구한 뒤 **Resume**을 누릅니다. 중단된 시간은 모니터링 시간에 포함되지 않습니다.

네트워크 디버깅 중 모니터가 멈추면 Jiumi는 마지막으로 사용한 포트를 시도하거나 로컬 포트를 다시 찾아 세션을 이어 가려고 합니다. 포트가 없거나 허용이 필요하면 카드에 표시됩니다.

무선 디버깅을 쓸 때는 USB 디버깅도 함께 켜 두는 것이 좋습니다. 무선 디버깅만 켜 두면 Wi-Fi가 끊길 때 시스템이 디버깅 서비스를 종료해 모니터링이 끝날 수 있습니다. **Settings › Connection › Backup connection**은 기본적으로 꺼져 있으며, 기기 내부로 제한된 ADB 포트를 시스템이 이미 제공하는 경우에만 사용할 수 있습니다. Jiumi는 그 포트를 검증해 재사용하고 새 포트는 열지 않습니다. 자세한 내용은 [설정 가이드](https://jiumi.ybblab.com/en/download/)를 참고하세요.

## 개인정보 보호와 한계

- **기록은 휴대전화에 저장됩니다.** Jiumi는 계정을 사용하지 않으며 모니터링 기록을 업로드하지 않습니다. 앱은 GitHub에서 업데이트를 확인할 수 있습니다. 업데이트를 선택하면 APK를 다운로드하고 파일 크기, SHA-256 해시, 서명을 확인합니다. 업데이트 확인 기능은 끌 수 있습니다.
- **기록에는 활동과 연결 정보가 담깁니다.** Jiumi는 권한이 사용되었거나 접근이 거부된 사실을 보여 줄 수 있습니다. 메시지, 비밀번호, 네트워크 전송 내용은 볼 수 없습니다.
- **확인할 수 있는 범위는 시스템에 따라 달라집니다.** 짧은 연결은 샘플링 사이에 끝날 수 있으며, 파일을 직접 읽는 등의 활동은 사용할 수 있는 신호를 남기지 않을 수 있습니다. 연결별 트래픽을 보려면 Android 14 이상과 시스템 지원이 필요합니다. Jiumi는 오탐을 줄이기 위해 확인할 수 없는 일부 활동을 제외합니다.
- **개요와 순위는 집계 방식이 다릅니다.** 개요는 Android가 시간대별로 보존한 횟수로 보완되므로 모니터링 시작 전 시간이 포함될 수 있습니다. 순위는 Jiumi의 개별 기록만 셉니다. 세션이 30일을 넘으면 **Session** 개요와 알림 요약은 아직 보관 기간에 있는 최근 30일만 집계하며, **30 days**와 같은 범위입니다.
- **기록은 30일 동안 보관됩니다.** 그보다 오래된 모니터링 데이터는 기간이 지나면서 삭제됩니다. 앱에 대해 직접 한 작업 기록은 유지됩니다. 내보내기, 개요, 순위는 이 기간을 대상으로 합니다.
- **모니터링 중에는 배터리 소모가 늘어납니다.** 소모량은 앱 활동에 따라 달라집니다. 모니터링이 필요하지 않을 때는 알림에서 중지하세요.

## 소스에서 빌드

JDK 17과 Android SDK가 필요합니다.

```sh
cd code
./gradlew :app:assembleDebug
```

모니터링 분류, 주의 규칙, 보호 대상 앱은 [규칙 디렉터리](../../code/app/src/main/assets/rules/)에서 설정합니다. 코드 구조와 기여 방법은 [CONTRIBUTING.md](../../CONTRIBUTING.md)를 참고하세요.

## 기여 및 라이선스

이슈와 풀 리퀘스트를 환영합니다. 보안 문제는 [SECURITY.md](../../SECURITY.md)의 안내에 따라 비공개로 신고해 주세요.

Jiumi에는 [Apache License 2.0](../../LICENSE)이 적용됩니다. 타사 구성 요소와 라이선스는 [NOTICE](../../NOTICE)에 나와 있습니다. 본인이 소유하거나 사용 권한을 받은 기기에서 Jiumi를 사용하세요.

## 스타 추이

<a href="https://www.star-history.com/#ybblab/Jiumi&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=ybblab/Jiumi&amp;type=Date&amp;theme=dark" />
    <img alt="Jiumi의 GitHub 스타 추이 그래프" src="https://api.star-history.com/svg?repos=ybblab/Jiumi&amp;type=Date" />
  </picture>
</a>

<div align="center">

**Jiumi가 앱 활동을 파악하는 데 도움이 되었다면 GitHub에서 ⭐를 눌러 주세요.**

</div>
