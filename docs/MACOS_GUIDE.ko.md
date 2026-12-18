# AVNC macOS 기능 확장 가이드 (다중 모니터 단일 선택 & 한글·영문 입력)

> 🌐 **언어**: [English (`MACOS_GUIDE.md`)](MACOS_GUIDE.md) | **한국어**
> 📄 **원본 프로젝트**: [원본 AVNC `Readme.md`](../Readme.md) (수정 없이 원형 유지)

이 문서는 Android용 **AVNC** 포크에 추가한 **macOS 내장 화면 공유(`screensharingd`, RFB `003.889`) 전용 기능과 버그 수정**을 정리한 사용자·기술 가이드입니다.

1. **macOS 다중 모니터 서버에서 단일 디스플레이 선택 (`RFB 3.889`)**
2. **안드로이드 스크린 키보드 한글·영문 입력 문제 근본 해결**
3. **화면 갱신 멈춤 방지 및 터치·포인터 정확도 개선**

---

## 1. macOS 다중 모니터 서버에서 단일 디스플레이 선택 (`RFB 3.889`)

### 배경
외장 모니터가 여러 대 연결된 맥의 내장 VNC(화면 공유) 서버에 일반 VNC 클라이언트로 접속하면 모든 모니터가 가로로 이어 붙은 하나의 거대한 화면으로 표시됩니다. 반면 맥 내장 **화면 공유(Screen Sharing)** 앱은 **고성능(High Performance) → 가상 디스플레이 2개(2 Virtual Displays) → 보기(View) → 디스플레이 1(Display 1)** 선택으로 원하는 모니터 1개만 깔끔하게 표시합니다.

기존 LibVNCClient는 표준 RFB `3.8`만 지원하므로 Apple 전용 확장인 가상 디스플레이 구성(`0x1d`), 디스플레이 레이아웃 수신(`1105`), 단일 디스플레이 전환(`0x0d`)을 처리할 수 없었습니다.

### 사용 방법
1. 맥에서 **시스템 설정 → 일반 → 공유 → 화면 공유**를 켭니다.
2. AVNC에서 **서버 프로필 추가 / 편집 → 고급(Advanced)**을 엽니다.
   - **호스트 / 포트**: 맥의 IP 또는 호스트명, 포트 `5900`
   - **보안(Security)**: `자동(Auto)`(권장) 또는 `macOS / ARD` (타입 `30`)
   - **사용자 이름 / 암호**: 맥 로그인 계정 정보 (RFB `3.889` 디스플레이 확장 기능은 Apple 계정 인증 시 활성화되며, VNC 전용 암호만 쓰는 서버는 표준 LibVNCClient로 자동 폴백합니다.)
   - **macOS 디스플레이 모드**:
     - `표준 (물리 디스플레이)` — 맥에 연결된 물리 모니터(최대 6개) 중 1개를 선택해 표시
     - `고성능: 가상 디스플레이 1개` — 단일 가상 디스플레이 생성 요청(`0x1d`)
   - **초기 표시 디스플레이**:
     - `디스플레이 1` ~ `디스플레이 6` 중 1개 선택 — 접속 직후 선택한 단일 디스플레이로 자동 전환(`0x0d`)
3. **접속 중 실시간 디스플레이 전환**:
   - 뷰어 화면에서 **툴바**를 열고 **디스플레이(Display)** 아이콘(`ic_displays`)을 탭합니다.
   - 해상도를 보며 최대 6개 중 **1개의 단일 디스플레이(`디스플레이 1`~`디스플레이 6`)**를 즉시 전환할 수 있습니다.
4. **`vnc://` URI 지원**:
   - 프로필 내보내기/가져오기 및 `vnc://` URI에서 `AppleDisplayMode`(`0`/`1`)와 `AppleInitialDisplay`(`1`~`6`) 파라미터를 그대로 보존합니다.

### 두 클라이언트 동시 접속 시 동작
같은 맥에 두 대의 클라이언트가 동시에 접속하면:
- macOS `screensharingd`는 **하나의 데스크톱 세션(창 포커스, 입력 프롬프트, 커서)**을 공유합니다.
- 어느 모니터 1개를 표시할지(`디스플레이 1`~`디스플레이 6`)는 **클라이언트마다 독립적으로 선택**할 수 있습니다.
- 양쪽 클라이언트 모두 같은 디스플레이(예: 둘 다 `디스플레이 1`)를 선택하면 실시간으로 동일한 화면을 보게 됩니다.
- 가상 디스플레이 구성은 Mac 전체에 하나뿐이라 모든 접속이 공유합니다. 그래서 AVNC는 다른 접속이 이미 가상 디스플레이를 쓰고 있으면 `고성능` 프로필이라도 가상 디스플레이를 만들거나 크기를 바꾸지 않고, 있는 디스플레이 중 하나를 선택해 보기만 합니다. AVNC가 먼저 만든 뒤 다른 접속이 구성을 바꾼 경우에도 그때부터 크기 조절을 멈춥니다.
- 한계: 가상 디스플레이를 쓰지 않는(표준 모드) 다른 접속이 있는지는 서버가 알려 주지 않습니다. 그런 접속이 있을 때 `고성능` 프로필로 접속하면 Mac의 디스플레이 구성이 바뀝니다. 다른 접속과 함께 쓸 때는 `표준` 프로필이 안전합니다.

### 아키텍처 및 프로토콜 구현 (`AppleRfb.h` / `AppleRfb.cpp`)
- **비파괴 프로토콜 감지**: 소켓 연결 직후 `appleRfbPeekIsAppleBanner()`가 `MSG_PEEK`로 배너 12바이트를 확인해 `RFB 003.889\n`(또는 `003.888\n`)이면 네이티브 `AppleRfbClient`로 진입하고, 일반 VNC 서버나 VncAuth 전용 서버는 기존 LibVNCClient 경로로 매끄럽게 폴백합니다.
- **Apple 인증 & 암호화 레코드 계층**:
  - OpenSSL 3 / LibreSSL 기반으로 **Apple SRP(36)**, **RSA-SRP / RSA1-Plain(33)**, **Apple DH(30)** 인증을 C++ STL 없이(`-DANDROID_STL=none`) 구현했습니다.
  - `ViewerInfo(0x21)` → `SetMode(0x0a)` → `AutoPasteboard(0x15)` → `SetEncryption(0x12)` → `1103(0x44f) Rekey` 교환으로 AES-128-CBC + SHA-1 시퀀스 검증 레코드 계층을 활성화합니다.
- **단일 가상 디스플레이 & 최대 6개 중 단일 선택**:
  - `가상 디스플레이 1개` 선택 시, 첫 `1105 DisplayLayout`에 가상 디스플레이가 없을 때만 `0x1d`(`SetDisplayConfiguration`, `display_count = 1`)를 전송합니다.
  - 서버의 `1105(0x451) DisplayLayout`을 파싱해 최대 6개 디스플레이 목록·해상도·`scale`을 갱신하고, 프로필의 `initialDisplayIndex`(`1..6`, 범위 외는 `1`로 폴백)를 `0x0d`(`SetDisplay`)로 자동 선택해 항상 단일 모니터만 표시합니다.
- **DB 마이그레이션**: Room `MainDb`를 스키마 `v7 → v8`([`8.json`](../app/roomSchema/com.gaurav.avnc.model.db.MainDb/8.json))로 마이그레이션해 `appleDisplayMode`, `appleInitialDisplay` 컬럼(기본값 `0`)을 추가했습니다.

---

## 2. 안드로이드 스크린 키보드 한글·영문 입력 문제 근본 해결

### 기존에 한글 입력이 깨지던 5가지 근본 원인
안드로이드 스마트폰/태블릿에서 macOS VNC로 한글과 영문을 입력할 때 다음 5가지 문제가 복합적으로 작용했습니다.

1. **구형 X11 한글 키심 무시**: 기존 AVNC는 더미 `BaseInputConnection(this, false)` 위에서 한글을 구형 X11 한글 키심(`0x0ea1..`)으로 변환해 보냈는데, macOS `ScreensharingAgent`는 이를 인식하지 못하고 상위 워드가 `0x0100`인 BMP 유니코드 키심(`0x01000000 | utf16_code_unit`)만 처리합니다.
2. **Android IME 선택·조합 상태 미보고(삼성 키보드·Gboard 한글 조합 붕괴)**: 풀 에디터 `BaseInputConnection(this, true)`는 `Selection(0, 0)` 초기화, `EditorInfo.initialSelStart/End` + `EditorInfoCompat.setInitialSurroundingText`, 배치 편집, 그리고 매 편집마다 `InputMethodManager.updateSelection(view, selStart, selEnd, compStart, compEnd)` 보고가 필수입니다. 이를 빠뜨리면 삼성 키보드·Gboard가 조합 중인 한글 영역(`ㅎ → 하 → 한`)을 추적하지 못해 글자가 누락·중복되거나 자모가 분리됩니다.
3. **이중 IME 충돌 (`Android 한글 IME` vs `macOS 두벌식 IME`)**: 안드로이드 스크린 키보드로 한글을 입력할 때 맥까지 `2SetKorean` IME로 전환하면 두 입력기가 충돌합니다. 맥이 IME 상태(`isInputMethod == true`)일 때는 `ScreensharingAgent`가 `0x04` 키 이벤트를 macOS TSM으로 넘겨 `0x0100XXXX` 한글 키심이 드롭되고 영문도 한글 자모(`abc` → `ㅁㅠㅊ`)로 변질됩니다.
4. **`0x1f` 능력 비트 오판**: `ServerInit.serverCommands`에서 `0x1f` 비트만 검사하면, `0x15`(`AutoPasteboard`)로 클립보드 공유를 광고하는 실제 macOS 서버에서 `0x1f` 폴백이 비활성화되는 문제가 있었습니다.
5. **자모 단위 비원자적 `Cmd+V` 경쟁**: 조합 중인 자모(`ㅎ`, `하`, `한`)마다 `BackSpace` + `0x1f` + 4개의 분리된 `0x10 Cmd+V`를 연속 전송하면 macOS `NSPasteboard`(`pboard`) IPC와 경쟁해 이전 클립보드 내용이 붙거나 글자가 깨졌습니다.

### 해결 아키텍처

```text
Android 스크린 키보드 (삼성 키보드 / Gboard / 네이버 스마트보드 등)
  │  안드로이드 기기 내에서 한글 조합 및 한/영 전환 즉시 처리 (지연 0ms)
  ▼
InputView (BaseInputConnection(this, true))
  │  • Selection(0, 0) + EditorInfoCompat.setInitialSurroundingText 초기화
  │  • batch { ... } + 매 편집마다 imm.updateSelection(...) 보고
  │  • BreakIterator 기반 deleteBackward() + 화면 터치/엔터 시 조합 flush 후 restartInput()
  ▼
Dispatcher / MacKeyboardSync (1109 KeyboardSource)
  ├─ 암호 입력창 → 키 이벤트만 전송
  ├─ 일반 자판 → BMP 문자를 유니코드 키 이벤트로 전송
  └─ 입력기 사용 중 또는 BMP 밖 이모지 → 확정한 글을 임시로 붙여넣기
```

### 한영 전환

- 안드로이드에서는 평소처럼 화면 키보드의 한/영 키를 사용하세요. 같은 맥을 여러 곳에서 사용하면 입력 상태도 공유됩니다. AVNC는 접속하거나 안드로이드에서 글을 보낼 때 맥이 한글 입력 상태라고 알려 온 경우에만 영문 전환을 시도합니다.
- **구름 입력기**에서는 `Shift+Space`를 한 번 보냅니다. 구름에서 Han 2set과 QWERTY를 한 쌍으로 쓸 때 이 두 모드 사이를 오갈 수 있습니다. **맥 기본 한글 입력기**에서는 `Control+Space`를 한 번 보냅니다. 이 키로 돌아가는 입력 소스는 맥의 단축키 설정과 직전에 사용한 자판에 따라 달라집니다.
- 이미 영문이거나 다른 언어를 쓰고 있을 때, 입력 상태를 알 수 없을 때, 암호 입력창이나 보기 전용 접속에서는 자동 전환하지 않습니다. 응답이 늦어도 `U.S.`나 `ABC`를 이름으로 지정하지 않습니다. 창을 다시 열거나 암호 입력을 마친 뒤에 이전 요청을 반복하지도 않습니다.
- 단축키를 바꿔 둔 맥에서는 입력 메뉴에서 원하는 자판을 고르세요. 외장 키보드의 한/영 키로도 직접 전환할 수 있습니다. 맥에서 직접 한글로 전환한 경우 안드로이드에서 다음 글을 보낼 때까지 그대로 둡니다.

### 글을 전달하는 방식

맥에서 구름 QWERTY를 포함한 입력기를 사용하면 `InputView`가 조합 중인 글을 안드로이드에 보관합니다. 붙여넣기를 지원하는 맥에서는 `appleRfbPasteText`가 확정한 글을 임시 클립보드로 전송한 뒤 `Command+V` 키의 누름과 뗌을 한꺼번에 보냅니다. 입력이 1.2초 동안 없으면 보관해 둔 클립보드 복원을 시도합니다. 일반 자판에서는 `appleRfbSendTextDiff`가 유니코드 키 이벤트로 글을 보냅니다. 암호 입력창에는 키 이벤트만 전달합니다.

---

## 3. 화면 갱신 멈춤 방지 및 터치·포인터 정확도 개선

### 화면 갱신 정지(프레임 멈춤) 복구
- **Rekey 도중 `DisplayLayout` 재무장**: `pendingRekey` 상태에서 `1105 DisplayLayout`이 먼저 도착한 경우에도 레코드 계층 활성화 직후 초기 디스플레이 선택 및 `sendUpdateArm(true)`가 누락되지 않도록 수정했습니다.
- **2단계 프레임 정지 워치독 (`maybeKickStalledFramebuffer`)**:
  - `250ms` 주기로 폴링하며, Sender/Receiver 스레드 간 입력 활동 플래그를 lock-free atomic(`__atomic_load_n`/`__atomic_store_n`)으로 안전하게 공유합니다.
  - 키·터치·텍스트 입력 후 **`180ms`** 안에 픽셀 갱신이 없으면 즉시 증분 `0x03` + `0x09` 복구를 요청합니다.
  - 증분 복구 후 **`650ms`** 동안 여전히 픽셀이 오지 않으면 **비증분 전체 갱신(`0x03`, `incremental = 0`)**을 1회 에스컬레이션해 macOS가 현재 화면 전체를 재전송하게 합니다.
  - `0x09` 자동 푸시 정지가 2회 감지되면 세션 전체를 **연속 증분 `0x03` Pull 모드**로 자동 승격하며, 유휴 상태에서도 **`1.5초`**마다 10바이트 증분 `0x03`을 요청해 다른 클라이언트나 원격 애니메이션 변화가 항상 반영됩니다.
- **Zlib & Android 레이아웃 동기화**: `zlibDecoderInflate`의 `avail_in == 0 && avail_out == 0` 경계 조건을 수정하고, API 30+ `LayoutManager.hookInsetsListener`의 `applyInsets()` 즉시 호출, `Renderer.onSurfaceChanged()`의 뷰포트 크기 동기화, 키보드 표시 중 가상 디스플레이 재구성(`0x1d`) 방지를 적용했습니다.

### 터치·포인터 전달 정확도
- **선택 디스플레이 `pointerScale` 적용**: `displays[0]` 대신 현재 선택된 디스플레이(`currentDisplayId`)의 `scale`을 사용하고, 수신 커서 좌표(`1100`/`-232`)의 중복 스케일링을 제거했습니다.
- **Apple `0x10` 암호화 포인터 이벤트**: 새 좌표 탭 시 `0x05(mask = 0)` 커서 사전 이동 후 정확한 `clickCount(1..7)`가 담긴 `0x10` 암호화 포인터 메시지와 `25ms` 클릭 홀드 간격(`insertAppleClickHoldDelay`)으로 클릭·더블클릭·포커스 전환을 안정화했습니다.
- **스크롤 휠 `0x05` 분리**: 스크롤 휠 비트(`0x08`/`0x10`/`0x20`/`0x40`)는 `screensharingd` 규격대로 `0x05` `PointerEvent`로만 보내 `0x10` `clickCount`를 오염시키지 않습니다.

---

## 4. 주요 추가·수정 파일

| 영역 | 파일 |
| --- | --- |
| 네이티브 Apple RFB 3.889 | [`AppleRfb.h`](../app/src/main/cpp/AppleRfb.h), [`AppleRfb.cpp`](../app/src/main/cpp/AppleRfb.cpp), [`native-vnc.cpp`](../app/src/main/cpp/native-vnc.cpp), [`ClientEx.h`](../app/src/main/cpp/ClientEx.h), [`Cursor.h`](../app/src/main/cpp/Cursor.h), [`app/CMakeLists.txt`](../app/CMakeLists.txt) |
| 디스플레이 선택 & 저장 | [`RemoteDisplay.kt`](../app/src/main/java/com/gaurav/avnc/vnc/RemoteDisplay.kt), [`ServerProfile.kt`](../app/src/main/java/com/gaurav/avnc/model/ServerProfile.kt), [`MainDb.kt`](../app/src/main/java/com/gaurav/avnc/model/db/MainDb.kt), [`8.json`](../app/roomSchema/com.gaurav.avnc.model.db.MainDb/8.json), [`VncUri.kt`](../app/src/main/java/com/gaurav/avnc/vnc/VncUri.kt), [`ProfileEditor.kt`](../app/src/main/java/com/gaurav/avnc/ui/home/ProfileEditor.kt), [`Toolbar.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/Toolbar.kt) |
| 한글·영문 입력 & 키보드 동기화 | [`RemoteKeyboardSource.kt`](../app/src/main/java/com/gaurav/avnc/vnc/RemoteKeyboardSource.kt), [`MacKeyboardSync.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/input/MacKeyboardSync.kt), [`InputView.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/input/InputView.kt), [`InputHandler.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/input/InputHandler.kt), [`Dispatcher.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/input/Dispatcher.kt), [`KeyHandler.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/input/KeyHandler.kt), [`VirtualKeys.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/VirtualKeys.kt) |
| 세션·렌더링·포인터 | [`VncClient.kt`](../app/src/main/java/com/gaurav/avnc/vnc/VncClient.kt), [`RemoteSession.kt`](../app/src/main/java/com/gaurav/avnc/session/RemoteSession.kt), [`Messenger.kt`](../app/src/main/java/com/gaurav/avnc/session/Messenger.kt), [`VncViewModel.kt`](../app/src/main/java/com/gaurav/avnc/viewmodel/VncViewModel.kt), [`VncActivity.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/VncActivity.kt), [`LayoutManager.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/LayoutManager.kt), [`Renderer.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/gl/Renderer.kt), [`PointerModes.kt`](../app/src/main/java/com/gaurav/avnc/ui/vnc/input/PointerModes.kt) |
| 테스트 & 빌드 | [`RemoteDisplayTest.kt`](../app/src/test/java/com/gaurav/avnc/vnc/RemoteDisplayTest.kt), [`MacKeyboardSyncTest.kt`](../app/src/test/java/com/gaurav/avnc/vnc/MacKeyboardSyncTest.kt), [`app/build.gradle.kts`](../app/build.gradle.kts), [`build.gradle.kts`](../build.gradle.kts) |

---

## 5. 빌드 및 검증

```bash
# Android JVM 단위 테스트 실행 (RemoteDisplayTest + MacKeyboardSyncTest)
./gradlew :app:testDebugUnitTest --no-daemon

# Android 계측 테스트 컴파일 확인
./gradlew :app:compileDebugAndroidTestKotlin --no-daemon

# 디버그 APK 빌드 (출력: app/build/outputs/apk/debug/AVNC-v<versionName>.apk)
./gradlew :app:assembleDebug --no-daemon
```

안드로이드 에뮬레이터와 맥 입력기 전환을 포함한 버전별 검증 내역은 [기능 추가 이력](기능%20추가%20history.md)에서 확인할 수 있습니다.
