<p align="center">
  <img src="docs/images/mascot.png" alt="금고냥: 바이저를 쓴 로봇 고양이와 노란 자물쇠" width="180">
</p>

<h1 align="center">금고냥 · HackNyang PVC</h1>
<p align="center"><b>Password Vault Center</b></p>
<p align="center">회원가입도, 우리 서버도 없이 내 폰 안에만 두는 한국어 비밀번호 금고</p>

<p align="center">
  <img alt="version" src="https://img.shields.io/badge/version-0.2.0--dev-2563eb">
  <img alt="Android" src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3ddc84">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff">
  <img alt="backup" src="https://img.shields.io/badge/backup-KDBX%204%20(KeePass)-0f766e">
  <img alt="tests" src="https://img.shields.io/badge/unit%20tests-179%20passing-16a34a">
  <img alt="lang" src="https://img.shields.io/badge/한국어-기본-f59e0b">
</p>

<p align="center">
  <a href="#주요-기능">주요 기능</a> ·
  <a href="#아키텍처">아키텍처</a> ·
  <a href="#화면">화면</a> ·
  <a href="#검증-기록">검증 기록</a> ·
  <a href="#security--trust">Security &amp; Trust</a> ·
  <a href="#로드맵">로드맵</a> ·
  <a href="#빠른-시작">빠른 시작</a>
</p>

금고냥은 부모님도 쓸 수 있게 만든 안드로이드 비밀번호 금고예요. 비밀번호는 폰 안에서 암호화되어 폰의 보안 칩 열쇠와 묶이고, 회사 서버에 올라가지 않아요. 백업은 누구나 열 수 있는 표준 KeePass(KDBX) 파일이라서, 금고냥이 사라져도 복구 카드만 있으면 KeePassXC 같은 다른 프로그램으로 되살릴 수 있어요.

> [!NOTE]
> 지금은 개발 중인 `0.2.0-dev` 판이에요. 정식 출시 전이라 **진짜 비밀번호를 넣지 마세요.** 앱 안에도 같은 경고가 떠요. 캐릭터 이름은 금고냥(Vault)이고, 저장소 이름 PVC는 제품군 안에서 쓰는 이름이에요.

<p align="center"><img src="docs/screenshots/home.png" alt="금고 목록 화면: 최근 7일 동안 쓴 것, 나머지로 묶인 시험용 항목" width="300"></p>

## 주요 기능

| 영역 | 하는 일 | 쓰는 것 | 상태 |
|---|---|---|---|
| 금고 | 로그인, 생활 비밀번호, 기기, 비밀 메모, 카드, 신분증, 와이파이 7종류. 초성 검색, 즐겨찾기, 최근 쓴 것 묶음 | AES-256-GCM, Argon2id | 구현, Galaxy S24+ 확인 |
| 잠금 | 금고 비밀번호 + 폰 보안 칩(StrongBox/TEE) 열쇠, 지문으로 열기, 앱을 벗어나면 바로 잠금 | Android Keystore, BiometricPrompt | 구현, Galaxy S24+ 확인 |
| 비밀번호 만들기 | 강하게, 읽기 쉽게(단어 조합), 입력 쉽게, 숫자만. 강도 막대 | SecureRandom | 구현 |
| 2단계 인증 코드 | 사이트의 설정 키나 QR 코드로 등록하면 6자리 코드를 보여 줌 | RFC 6238 TOTP, CameraX + ZXing | 구현 (QR 찍기는 폰 실측 전) |
| 자동 채우기 | 다른 앱과 브라우저의 로그인 칸에 "금고냥으로 채우기". 가짜 주소는 맞다고 보지 않음 | Android Autofill | 구현 (에뮬레이터 확인) |
| 패스키 | 크롬, 삼성 인터넷 같은 브라우저의 https 사이트에서 패스키 만들기와 로그인 | Credential Manager, ES256 | 구현 (실제 사이트 확인 전) |
| 비밀번호 점검 | 약한, 겹치는, 1년 넘게 그대로인 비밀번호를 폰 안에서 찾음 | 폰 안 계산 | 구현 |
| 유출 확인 | 누를 때만. 비밀번호 지문(SHA-1)의 앞 5글자만 보내고 비교는 폰 안에서 | Have I Been Pwned 범위 조회 | 구현 (에뮬레이터 확인) |
| 해킹 사고, 2단계 인증 소식 | 공개 목록 전체를 내려받아 폰 안에서 비교. 사고 뒤 안 바꾼 비밀번호, OTP를 켤 수 있는 사이트 | HIBP 사고 목록, 2FA Directory | 구현 (에뮬레이터 확인) |
| 백업과 복구 | KDBX 백업 파일 + 종이 복구 카드. 복구 연습, 이전 금고로 되돌리기 | kotpass, Bouncy Castle | 구현, KeePassXC·KeePassDX로 열림 확인 |
| 드라이브 자동 백업 | 구글 드라이브 같은 곳에 파일 하나를 정해 두면 바뀐 게 있을 때 잠글 때마다 덮어쓰고 다시 읽어 확인 | SAF | 구현 (한쪽 방향 백업) |
| 옮겨오기 | 크롬, 삼성 인터넷, 엣지, 파이어폭스, 비트워든, 1Password, 라스트패스 CSV | 폰 안 처리 | 구현 |
| 사이트 아이콘, 바꾸러 가기 | 아이콘은 켤 때만 각 사이트에서 직접 받음. 사이트의 비밀번호 바꾸기 화면 열기 | `/.well-known/change-password` | 구현 |

아직 없는 것: 여러 폰 사이 양방향 동기화, 공유, 이메일 별칭, 은행 앱 전용 OTP, 삼성 패스 암호화 내보내기(.spass) 읽기, 영어 화면. 알려진 한계는 [docs/testing/TEST_MATRIX.md](docs/testing/TEST_MATRIX.md)에 있어요.

## 아키텍처

```
┌──────────────── 폰 (com.hacknyang.pvm) ────────────────┐
│ Compose 화면 (ui/)        자동 채우기·패스키 (autofill/) │
│          │                          │                    │
│          ▼                          ▼                    │
│ VaultSession (session/)  ── 금고를 열고 닫는 단 한 곳     │
│   │  암호화 (crypto/): Argon2id → AES-256-GCM            │
│   │  열쇠 (keys/): Keystore StrongBox/TEE, 지문 열쇠      │
│   ▼                                                      │
│ noBackupFilesDir/vault  (원자적 저장, 손상 감지)          │
│ 백업 (backup/): KDBX 4 ── 사용자가 고른 곳(SAF)           │
└──────────────────────────────────────────────────────────┘
        누를 때만 인터넷: 유출 확인(5글자), 공개 목록, 아이콘
```

- 금고를 여는 코드는 `VaultSession` 한 곳뿐이고, 화면은 암호화를 직접 하지 않아요.
- 암호화, 금고 파일, KDBX 처리는 순수 Kotlin이라 PC에서 단위 테스트로 검증해요.
- 우리 서버는 없어요. 금고와 비밀번호를 밖으로 보내는 코드가 없고, 인터넷은 사용자가 누르는 기능에만 써요.
- 화면 캡처 막기(FLAG_SECURE), 앱을 벗어나면 즉시 잠금, 키보드 학습 막기, 복사 30초 뒤 지우기 시도.

자세한 구조는 [ARCHITECTURE.md](docs/architecture/ARCHITECTURE.md), 결정 기록은 [DECISIONS.md](docs/architecture/DECISIONS.md), 위협 모델은 [THREAT_MODEL.md](docs/architecture/THREAT_MODEL.md)에 있어요.

## 화면

| 금고 목록 | 항목 보기 |
|---|---|
| <img src="docs/screenshots/home.png" width="260" alt="금고 목록: 색 동그라미 아이콘과 복사 버튼이 있는 항목들"> | <img src="docs/screenshots/item.png" width="260" alt="로그인 항목: 아이디, 가려진 비밀번호, 비밀번호 바꾸러 가기"> |
| 최근 쓴 것과 나머지로 묶고, 줄마다 바로 복사 | 칸을 누르면 복사, 사이트의 비밀번호 바꾸기 화면으로 바로 |

| 비밀번호 만들기 | 보안 탭 |
|---|---|
| <img src="docs/screenshots/generator.png" width="260" alt="비밀번호 만들기: 숫자는 파랑, 기호는 주황으로 보이는 비밀번호와 길이 막대"> | <img src="docs/screenshots/security.png" width="260" alt="비밀번호 점검 요약 카드와 약한·겹치는·오래된 비밀번호 수"> |
| 숫자는 파랑, 기호는 주황으로 구분 | 한 줄 요약과 손볼 비밀번호 수 |

모든 화면은 2026-12-13 개발판(`0.2.0-dev`)을 Android 에뮬레이터에서 시험용 가짜 자료로 찍었어요. 실제 사용자 정보는 없어요.
## 검증 기록

| 단계 | 일자 · 커밋 | 결과 |
|---|---|---|
| 암호화·금고 파일·KDBX 기술 검증 | 2026-12-10 ~ 11 | PC 단위 테스트, 변형 입력 6만 건 거부 |
| Galaxy S24+ 실기기: 보안 칩 묶임, 지문, 재부팅·업데이트 유지 | 2026-12-11 ~ 12 | 통과 |
| KeePassXC(PC)·KeePassDX(폰)로 백업 열기 | 2026-12-12 | 통과 |
| 15개 기능 추가 (종류, OTP, 자동 채우기, 패스키, 유출 확인 등) | 2026-12-13 · `4a11c69` ~ `3a6428c` | 단위 테스트 179개 통과, 에뮬레이터 확인 |
| 화면 디자인 새로 (밝은 바탕, 파랑 기본색, 옅은 초록 안전 표시) | 2026-12-13 · `4f8cba1` ~ `d4545cf` | 에뮬레이터와 S24+에서 화면 확인, 코드 점검(lint) 오류 0 |

검증하지 않은 것: 패스키를 실제 사이트에서 만들고 로그인하기, QR 코드를 폰 카메라로 찍기, 실제 네트워크 트래픽 감시, 스마트 스위치 기기 이전(갤럭시 2대 필요), 보안 칩이 없는 폰. 전체 표는 [TEST_MATRIX.md](docs/testing/TEST_MATRIX.md)에 있어요.

## Security &amp; Trust

앱의 **보안 탭 > 금고냥은 이렇게 지켜요**에 나오는 자료와 같은 내용이에요. 대상: 커밋 `e526955`, 2026-12-13, 단위 테스트 179개.

**확인됨 8 · 확인 중 3 · 막힘 1 · 실패 0**

| 분야 | 무엇을 | 어떻게 | 결과 |
|---|---|---|---|
| 암호화 | 표준 시험 값으로 계산이 맞는지, 한 글자만 바꿔도 안 열리는지 | PC 자동 테스트, Galaxy S24+ | 확인됨 |
| 잠금과 비밀번호 | 쉬운 비밀번호 거부, 틀리면 기다리기, 강제 종료해도 유지 | PC 자동 테스트, Galaxy S24+ | 확인됨 (재부팅 뒤는 확인 전) |
| 폰 보안 칩 | 비밀번호가 보안 칩 열쇠와 묶임, 비밀번호만으로는 안 열림 | Galaxy S24+ (StrongBox) | 확인됨 |
| 지문 | 지문 없이는 지문 열쇠를 못 씀, 새 지문 등록 시 지문 열기 꺼짐 | Galaxy S24+ | 확인됨 |
| 정보가 새는 길 | 화면 캡처 막힘, 키보드 학습 막힘, 복사 30초 뒤 지우기 시도 | Galaxy S24+ | 확인 중 |
| 우리 서버 없음 | 금고·비밀번호를 보내는 코드 없음, 인터넷은 누를 때만 | 코드 검토, 단위 테스트, 에뮬레이터 | 확인 중 (트래픽 감시 전) |
| 저장과 손상 대비 | 저장 중 어느 단계에서 끊겨도 금고가 열림 | PC 자동 테스트 | 확인됨 |
| 백업 | KeePassXC·KeePassDX가 복구 암호로 엶, 다시 읽어 비교 | PC, Galaxy S24+ | 확인됨 |
| 복구 | 백업과 복구 카드로 되살림, 복구 연습, 되돌리기 | PC 자동 테스트, 에뮬레이터 | 확인됨 |
| 이상한 파일 막기 | 망가지거나 꾸민 금고·백업 파일 거부 | PC 자동 테스트 (6만 건) | 확인됨 |
| 기기 이전 | 스마트 스위치로 금고가 넘어가지 않는지 | 갤럭시 2대 필요 | 막힘 |
| 사용한 부품 | KeePass 부품의 빈틈 보완 | 코드 검토 | 확인 중 |

고친 문제: 백업 파일 끝부분 변조를 부품이 못 잡던 것, 부품 자체 비밀번호 계산을 검증된 라이브러리로 교체, 꾸민 백업 파일 사전 거부, 비밀번호가 실제로 바뀐 기록만 남기기, 열기 전 금고 파일 손상 감지.

| 어디서 보나 | 위치 |
|---|---|
| 앱 안 | 보안 탭 > 금고냥은 이렇게 지켜요 |
| 공개 자료(JSON) | [app/src/main/assets/security_status.json](app/src/main/assets/security_status.json) |
| 자료 원본 | [docs/testing/security_status.source.json](docs/testing/security_status.source.json) |
| 상세 검증표 | [docs/testing/TEST_MATRIX.md](docs/testing/TEST_MATRIX.md) |
| 생성 스크립트 | [scripts/make-security-status.ps1](scripts/make-security-status.ps1) |

실기기 원본 기록과 화면 증거는 개인 정보가 섞일 수 있어 저장소에 올리지 않아요.

## 로드맵

| 단계 | 작업 | 상태 |
|---|---|---|
| 1 | 암호화·금고 파일·KDBX 기술 검증 | 완료 |
| 2 | 금고, 잠금, 지문, 백업, 복구 카드, 복구 | 완료 |
| 3 | 서버 없이 되는 기능 15개 (OTP, 자동 채우기, 패스키, 유출 확인 등) | 완료 (일부 실기기 확인 전) |
| 4 | 상용 수준 화면 디자인 다듬기 | 다음 |
| 5 | 실기기 남은 검증, 트래픽 감시, 부품 취약점 검사, SBOM | 예정 |
| 6 | 개인정보 처리방침, 서명, Google Play 출시 | 예정 |

## 빠른 시작

아직 서명된 출시 파일(APK)은 없어요. 지금은 소스에서 직접 빌드해 개발판을 설치할 수 있어요.

```powershell
git clone https://github.com/hacknyang-back/PVC.git
cd PVC
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

- JDK 17 이상(Android Studio 번들 JDK 권장), Android SDK 37이 필요해요.
- 처음 열면: 금고 비밀번호 정하기 → 복구 카드 적어 두기 → (원하면) 지문 켜기.
- 자동 채우기와 패스키는 금고냥 **설정 > 자동 채우기**에서 폰 설정으로 가서 금고냥을 고르면 켜져요.

> [!IMPORTANT]
> 개발판이라 시험용 가짜 비밀번호만 넣으세요. 복구 카드를 잃어버리고 금고 비밀번호도 잊으면 아무도(금고냥도) 금고를 열 수 없어요. 그게 이 앱이 안전한 이유예요.

## 문서

| 문서 | 내용 |
|---|---|
| [ARCHITECTURE.md](docs/architecture/ARCHITECTURE.md) | 구조와 데이터 흐름 |
| [DECISIONS.md](docs/architecture/DECISIONS.md) | 설계 결정 기록 (ADR) |
| [THREAT_MODEL.md](docs/architecture/THREAT_MODEL.md) | 무엇을 막고 무엇은 못 막는지 |
| [KDBX_MAPPING.md](docs/architecture/KDBX_MAPPING.md) | 금고 항목과 KeePass 백업의 대응 |
| [TEST_MATRIX.md](docs/testing/TEST_MATRIX.md) | 검증 항목과 결과 |

라이선스는 아직 정하지 않았어요(Apache 2.0 검토 중). 정하기 전까지는 코드를 읽고 검토하는 것만 허용돼요. HackNyang, 금고냥 이름과 캐릭터는 HackNyang의 것이에요.
