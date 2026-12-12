# 검증 기록

상태는 PASS, FAIL, BLOCKED, NOT TESTED, N/A, ACCEPTED RISK 여섯 가지다. 실행하지 않은 것은 PASS로 적지 않는다. 실기기가 필요한 항목을 PC나 에뮬레이터 결과로 대체하지 않는다.

## 4.1 기술 검증: PC에서 가능한 부분 (2026-12-11)

- 커밋: `51dd7c9`
- 환경: Windows 11 Home 10.0.26300, AMD Ryzen 7 5800H, JDK 25.0.4.1(Android Studio 번들), Gradle 9.9.4, AGP 9.5.3, KeePassXC 2.8.0
- 명령: `gradlew :app:testDebugUnitTest --rerun-tasks`, `scripts\interop-keepassxc.ps1`, `gradlew :app:assembleDebug :app:assembleRelease`, `aapt2 dump permissions`, `aapt2 dump xmltree`
- 결과: 단위 테스트 74개 실행, 실패 0, 건너뜀 0
- 증거: `C:\dev\pvm-private\evidence\2026-12-11-techcheck-pc\` (테스트 결과 XML 8개, KeePassXC 출력)
- 데이터: 합성 데이터만 사용

| 조건 | 범위 | 상태 | 근거와 제한 |
|---|---|---|---|
| (a) | AES-GCM, Argon2id, HKDF 표준 벡터 | PASS (JVM) | `StandardVectorsTest` 8개: GCM 논문 시험 13, 14, 16, RFC 5869 A.1과 A.3, RFC 9106 5.3, 참조 구현 벡터. 실기기의 암호 제공자에서 같은 테스트를 다시 돌리는 것은 NOT TESTED |
| (a) | 변조, 틀린 비밀번호, 슬롯 바꿔치기 거부 | PASS (JVM) | `VaultCryptoTest`: 파일의 모든 바이트를 하나씩 바꿔 전부 거부 확인, 리비전 위조, 슬롯 맞바꾸기, 다른 금고의 슬롯 이식, 키 용도 분리, nonce 중복 없음 |
| (b) | 금고냥 KDBX를 KeePassXC(Windows)가 열고 매핑대로 보임 | PASS | `scripts/interop-keepassxc.ps1`: KeePassXC 2.8.0 CLI로 그룹 5개, 항목, 한글·기호·이모지, 태그, 휴지통 확인. 틀린 암호는 거부. GUI 화면으로 본 것은 아님 |
| (b) | KeePassXC에서 편집한 파일의 미지원 요소 보고 | PASS | `KeePassXcEditedFileTest`: 중첩 그룹, 새 그룹, 루트 항목, 첨부, 제목 수정을 가져오고 미지원 요소 6건을 보고 |
| (b) | KeePassDX(Android)가 엶 | BLOCKED | 실기기 미연결 |
| (c) | Windows 한글 입력 상태에서 KeePassXC에 비상 복구 암호 입력 | PASS (2026-12-12) | 핵냥이 KeePassXC 2.8.0 GUI에서 한글 입력 상태로 44자리와 하이픈을 손으로 쳐서 합성 백업을 엶. 화면 증거 없이 구두 보고 |
| (d) | pw로 열기, rk로 열기 후 새 비밀번호 설정 | PASS (JVM) | `VaultCryptoTest` |
| (d) | bio 슬롯: 실제 Keystore 키와 BiometricPrompt, 무효화, 재등록 | BLOCKED | 실기기 필요. 슬롯 처리 로직만 소프트웨어 대역 키로 확인했고 이것은 통과로 세지 않음 |
| (e) | 2.5 키 변경 표의 모든 경우와 직전 정상본 교체 | PASS (JVM) | `VaultCryptoTest`, `VaultStoreTest`: 일반 변경, 유출 의심(DEK 교체), 카드 교체, 카드 유출, 카드로 연 뒤 새 비밀번호. 변경 뒤 옛 비밀번호로 열리는 파일이 남지 않음 |
| (f) | 저장 단계별 강제 종료 주입 후 정상본 열림, 임시 파일 정리 | PASS (JVM, 주입) | `VaultStoreTest`: 일반 저장 5단계와 키 변경 7단계 각각에서 중단 후 항상 열림. 프로세스 실제 강제 종료와 전원 차단은 실기기에서 NOT TESTED |
| (g) | SAF 실제 제공자 쓰기, 재읽기, 파일명, 선택기 중 잠금 | BLOCKED | 실기기 필요. 구현 전 |
| (h) | Argon2id 저사양 실기기 시간과 메모리 | BLOCKED | 실기기 필요 |
| (h) | 8자리 숫자 전체 탐색 추정 | NOT TESTED | PC 참고값만 있음: 64MiB, 3회에서 추측 1번에 184ms(이 PC의 JVM, 코어 1개). 1억 번이면 코어 1개로 약 212일. 공격자의 최적화된 구현과 병렬 장비는 이보다 훨씬 빠르다고 보아야 함 |
| (i) | Compose의 IME 플래그, 접근성 민감 표시 | NOT TESTED (실기기) | 플랫폼 EditText에 플래그를 직접 지정(ADR-022). 에뮬레이터의 Gboard에서 시크릿 표시는 확인, 삼성 키보드와 접근성 민감 표시는 실기기에서 확인 필요 |
| (j) | 병합 Manifest에 INTERNET 없음 | PASS | 커밋 `a7dc35c`에서 재검사. INTERNET과 ACCESS_NETWORK_STATE 없음. 권한은 USE_BIOMETRIC, USE_FINGERPRINT(androidx.biometric), 앱 전용 내부 권한 하나뿐. 릴리스의 exported는 런처 Activity 하나(AndroidX가 넣는 exported 프로필 설치 수신기는 제거함), allowBackup=false, 릴리스는 debuggable 아님. 디버그 빌드에만 기술 검증 화면이 추가로 exported |
| (j) | 기기 이전 차단(Smart Switch) | BLOCKED | 갤럭시 2대 필요 |
| (k) | 검사 숫자와 44자리 입력 사용성 | NOT TESTED | ADR-012로 연기. 형식과 검사 숫자 로직은 `PolicyTest`로 확인 |

### 추가로 확인한 것
| 범위 | 상태 | 근거 |
|---|---|---|
| 금고 파일 파서 상한과 fuzz (CRY, INP) | PASS (JVM) | `VaultFormatTest`: KDF 비용 폭탄, 슬롯 수, 길이 거짓말, 잘림, 변형 입력 6만 건에서 형식 오류 외의 실패 없음 |
| 악성 KDBX (INP) | PASS (JVM) | `KdbxBackupTest`: KDF 비용 폭탄 즉시 거부, XML 외부 엔티티와 엔티티 확장 거부, 끝 블록 변조와 여분 바이트 거부, 임의 바이트 변조 120건 거부. Android의 XML 파서에서 다시 확인하는 것은 NOT TESTED. 압축 폭탄은 상한만 구현했고 실제 폭탄 파일로는 NOT TESTED |
| 금고 비밀번호 정책 (AUTH) | PASS (JVM) | `PolicyTest`: 같은 숫자, 연속, 반복 패턴, 날짜 3가지 표기, 흔한 비밀번호, 한글 NFC 정규화 |
| 비상 복구 암호 형식 (REC) | PASS (JVM) | `PolicyTest`: 거부 샘플링, 검사 숫자 규칙, 한 자리 오타 감지, 전각 숫자와 여러 하이픈 입력 보정 |

### 이번에 찾은 문제
1. Kotpass 0.13.0은 KDBX 끝 블록의 HMAC을 확인하지 않는다. 금고냥이 블록 체인을 직접 다시 확인하도록 보완했다(ADR-013).
2. Kotpass는 Argon2를 자체 구현으로 갖고 있다. Bouncy Castle로 바꿔 끼웠다(ADR-013).
3. Kotpass의 XML 파싱은 보안 설정 없이 플랫폼 파서를 쓴다. DOCTYPE과 ENTITY를 사전에 거부하도록 보완했다(ADR-013).
4. KeePass의 History는 비밀번호가 같은 이전 버전도 담는다. 가져올 때 비밀번호가 실제로 바뀐 것만 남기도록 했다(`KDBX_MAPPING.md`).
5. 잠금 해제 전에는 손상을 알 수 없다는 명세의 빈틈. 꼬리표 SHA-256으로 보완했다(ADR-014).

## 보안 보강 반영: PC에서 가능한 부분 (2026-12-12)

- 기준: 지시서 v2.3, ADR-016~019
- 명령: `gradlew :app:testDebugUnitTest`, `gradlew :app:assembleDebug :app:assembleRelease`
- 결과: 단위 테스트 100개 실행, 실패 0, 건너뜀 0 (이전 74개에 `DeviceBindingTest` 15개와 `AttemptThrottleTest` 11개 추가)
- 데이터: 합성 데이터만 사용
- 주의: 아래 PASS는 모두 소프트웨어 대역 키를 쓴 JVM 결과다. 실제 보안 칩이 키를 어떻게 지키는지는 이 결과로 말할 수 없다.

| 조건 | 범위 | 상태 | 근거와 제한 |
|---|---|---|---|
| (d2) | 결합된 pw 슬롯은 비밀번호와 기기 키가 모두 있어야 열림 | PASS (JVM, 대역 키) | `DeviceBindingTest`: 기기 키 없음, 다른 기기의 키, 틀린 비밀번호를 각각 거부. 파일과 비밀번호만으로 계산한 KEK로는 슬롯이 풀리지 않음 |
| (d2) | 기기 키가 사라져도 복구 카드로 열리고 새 키로 다시 결합됨 | PASS (JVM, 대역 키) | `DeviceBindingTest` |
| (d2) | 결합을 켜면 DEK가 바뀌고 결합 전 슬롯으로는 새 내용을 못 엶 | PASS (JVM, 대역 키) | `DeviceBindingTest` |
| (d2) | 키 변경이 끊겨 기기 키가 둘 남은 경우에도 열림 | PASS (JVM, 대역 키) | `DeviceBindingTest` |
| (d2) | 실제 Keystore HMAC 키 생성, StrongBox 우선과 TEE 폴백, 보안 수준 표시, 키 삭제 뒤 복구, HMAC 소요 시간 | BLOCKED | 실기기 필요. 기술 검증 화면 13~15번으로 S24+와 S10에서 확인 |
| (d2) | 재부팅, 앱 업데이트, 잠금 화면 변경, 지문 추가 뒤에도 기기 키가 유지되는지 | BLOCKED | 실기기 필요. 유지되지 않는 경우가 하나라도 있으면 설계를 다시 본다 |
| (l) | 틀린 입력 대기 시간표, 시계 되돌림, 시도 중 강제 종료, 기록 손상 | PASS (JVM) | `AttemptThrottleTest` 11개 |
| (l) | 실기기에서 재부팅과 강제 종료를 섞은 대기 확인 | BLOCKED | 실기기 필요. 기술 검증 화면 16번 |
| (m) | 모르는 포맷 버전, suite, kdf 식별자 거부 | PASS (JVM) | `DeviceBindingTest` |
| (m) | 파일의 kdf 식별자를 고쳐 결합을 벗기는 시도 거부 | PASS (JVM) | `DeviceBindingTest`: 비밀번호로도 복구 암호로도 열리지 않음 |
| (m) | 옛 형식을 새 형식으로 옮기는 절차 | N/A | 아직 포맷이 하나뿐이다. 두 번째 형식을 만들 때 검증 항목으로 추가한다 |
| LEAK | 다른 앱을 거친 유출 경로 점검(공유 Intent, 열린 컴포넌트, 파일 제공자, 딥링크, PendingIntent, 클립보드, 알림, 최근 앱 화면, 자동 완성, 접근성) | NOT TESTED | 릴리스의 외부에 열린 컴포넌트가 런처 하나인 것만 (j)에서 확인. 나머지는 화면 구현 뒤 실기기에서 |
| UI-SEC | 보안 상태 화면, 캡처 차단, 클립보드 지우기 시도, 백그라운드 즉시 잠금, 실패 기록 표시 | NOT TESTED | 화면 구현 전 |

## 4.1 기술 검증: S24+ 실기기 (2026-12-12)

- 커밋: `7b99bd6` 디버그 APK
- 기기: Galaxy S24+ (SM-S926N), Android 17 (API 37), 보안 패치 2026-11-05, RAM 약 11GB. 저사양 기기가 아니다
- 방법: 무선 디버깅으로 설치, 기술 검증 화면의 버튼 실행. 지문과 저장 위치 선택은 핵냥이 직접 함
- 증거: `C:\dev\pvm-private\evidence\2026-12-12-techcheck-s24plus\`
- 데이터: 합성 데이터만 사용

| 조건 | 범위 | 상태 | 근거와 제한 |
|---|---|---|---|
| (a) | 표준 벡터와 금고 자체 점검을 실기기 암호 제공자에서 재실행 | PASS (S24+) | 10개 통과. AES-GCM 제공자 AndroidOpenSSL |
| (d) | pw, rk로 열기 | PASS (S24+) | pw 약 0.64초(결합 전), rk 약 0.63초 |
| (d) | bio 슬롯: 실제 Keystore 키와 BiometricPrompt | PASS (S24+) | 인증 없이 키 사용은 거부됨, 지문 등록 뒤 슬롯 생성, 지문으로 열림(프롬프트 포함 약 1.5초). 인식 실패 1회 때 프롬프트 유지 확인 |
| (d) | bio 무효화(새 지문 등록) 뒤 pw로 열기와 재등록 | PASS (S24+) | 새 지문 등록 뒤 지문 키가 무효화됨(프롬프트 없이 "invalidated"), pw로는 열림, 죽은 슬롯 제거, 재등록 뒤 지문으로 열림. 화면 사진으로 확인. rk로 여는 경우는 따로 하지 않음 |
| (d2) | 기기 키 생성과 보안 수준 | PASS (S24+) | 시스템 보고 값 STRONGBOX. HMAC 1회 약 0.12~0.14초, 결과 일정 |
| (d2) | 비밀번호와 기기 키가 모두 있어야 열림 | PASS (S24+) | 결합 뒤 맞는 비밀번호만으로는 거부. 결합 뒤 pw 열기 약 0.85초 |
| (d2) | 기기 키 삭제 뒤 복구 암호로 열고 다시 결합 | PASS (S24+) | 삭제 뒤 pw는 "기기 키 없음"으로 거부, rk로 열림, 새 키(STRONGBOX)로 재결합 뒤 pw로 열림 |
| (d2) | 앱 강제 종료, 같은 서명 덮어 설치 뒤 기기 키 유지 | PASS (S24+) | `am force-stop`과 `adb install -r` 뒤 pw로 열림 |
| (d2) | 재부팅 뒤 기기 키 유지 | PASS (S24+) | 재부팅 뒤 pw로 열림(약 1.03초), device bound=true, fellBack=false. 핵냥이 보낸 화면 사진으로 확인 |
| (d2) | 지문 추가 뒤 기기 키 유지 | PASS (S24+) | 지문 키는 무효화됐지만 기기 키는 남아 pw로 열림(device bound=true) |
| (d2) | 잠금 화면 방식 변경 뒤 기기 키 유지 | NOT TESTED | |
| (d2) | TEE 폴백(StrongBox 없는 기기) | NOT TESTED | S24+에는 StrongBox가 있어 폴백 경로가 실행되지 않음. S10에서 확인 |
| (g) | SAF 쓰기, 다시 읽기, 한글 파일명 | PASS (S24+, 내 파일 Download) | `금고냥-백업-20261212-132358.kdbx`, 다시 읽은 바이트 일치, 임시 파일 삭제 확인. Google Drive는 BLOCKED(S24+의 저장 위치 목록에 드라이브가 없음: 다운로드와 내장 저장소뿐). USB, 선택기 중 잠금은 NOT TESTED. 선택기는 마지막 폴더를 기억해 다시 열었고 두 번째 저장도 됨. 파일 종류는 "BIN 파일"로 표시됨 |
| (g) | 복구 연습: 저장한 파일을 골라 미리보기 | PASS (S24+) | 3개 항목, 미지원 요소 없음 |
| (h) | Argon2id 시간과 메모리 | PASS (S24+만) | 19MiB 2회 약 0.13초, 46MiB 2회 약 0.31초, 64MiB 3회 약 0.63초, 128MiB 3회 약 1.3초. OOM 없음(앱 힙 상한 256MiB). 저사양 기기 측정은 BLOCKED(S10 대기) |
| (l) | 틀린 입력 대기 실기기 확인 | PASS (S24+) | 4회까지 대기 없음, 5회째 30초, 강제 종료 뒤에도 대기와 횟수 유지, 금고 파일 그대로. 재부팅 뒤는 NOT TESTED |
| (j) | 설치된 앱의 실제 권한 | PASS (S24+) | `dumpsys package`: USE_BIOMETRIC, USE_FINGERPRINT, 앱 전용 내부 권한뿐. INTERNET 없음 |
| (b) | KeePassDX로 열기 | PASS (S24+, 구두 보고) | 핵냥이 Play 스토어의 KeePassDX로 S24+에서 만든 백업을 복구 암호(하이픈 포함)로 엶. 금고냥 그룹 아래 로그인 정보 1, 생활 비밀번호 1, 기기 0, 비밀 메모 1, 휴지통 0으로 매핑과 일치. KeePassDX가 화면 캡처를 막아 사진 증거는 없음. 앱 버전 미기록 |

참고: 이 폰은 보안 설정 때문에 디버깅이 30분씩만 허용된다. 실기기 검증은 30분 단위로 묶어서 한다.

관찰: `adb install`은 폰의 모든 사용자 프로필에 앱을 설치한다. S24+에는 듀얼 메신저용 복제 프로필이 있어 아이콘이 한 벌 더 생겼고, 그쪽은 저장소와 Keystore가 따로라서 금고가 없다고 나온다(정상). 프로필마다 금고가 별개라는 점은 설치 안내와 사용 방법에 적어야 한다. 다음부터는 `adb install --user 0`으로 설치한다.

결정(2026-12-12, 핵냥): S10은 당분간 검증에서 뺀다. 그래서 (h)의 저사양 실기기 측정과 (d2)의 TEE 폴백 경로는 BLOCKED로 남는다. 통과로 바꾸지 않는다. StrongBox가 없는 폰을 쓰는 사람에게 주기 전에는 그런 폰 한 대에서 확인해야 한다.

## 화면 1단계: 처음 실행과 잠금 (2026-12-12)

PC 단위 테스트는 실제로 돌린 결과다. 에뮬레이터 확인은 화면이 뜨고 흐름이 이어지는지 본 것이며 실기기 통과가 아니다(에뮬레이터의 키 저장소와 지문은 실제 폰의 보호를 대신하지 못한다).

| 항목 | 상태 | 근거 |
|---|---|---|
| 세션 로직(만들기, 카드 확인과 결합, 열기, 대기, 기기 키 분실, 지문 슬롯, 손상 파일) | PASS (PC) | `VaultSessionTest` 16개. 전체 116개, 실패 0, 건너뜀 0 |
| 처음 실행 흐름: 환영, 비밀번호 설정(약한 숫자 거부, 두 번 입력), 카드 작성, 전체 재입력(틀린 묶음 고치기), 완료 | 에뮬레이터에서 확인 | Android 17(API 37) 에뮬레이터, 화면 글자와 화면 사진 |
| 틀린 비밀번호 5회째 대기, 앱 강제 종료 뒤 대기 유지, 대기 중 복구 카드로 열기, 새 비밀번호 설정, 틀린 입력 알림 | 에뮬레이터에서 확인 | 같음 |
| 앱을 나가면 잠김(3초 뒤 돌아오면 잠금 화면) | 에뮬레이터에서 확인 | 나가자마자 1초 안에 돌아오면 화면이 가려진 적이 없어 잠기지 않는다(onStop 기준) |
| 시스템 글자 200%에서 숫자판과 버튼이 화면 안에 있음, 카드 입력 칸이 따라 움직임 | 에뮬레이터에서 확인 | 화면 사진 |
| 화면 캡처 차단(FLAG_SECURE) | NOT TESTED (실기기) | 에뮬레이터의 `screencap`으로는 확인하지 않음 |
| 지문 등록과 지문으로 열기 화면, 지문 변경 뒤 재등록 제안 | NOT TESTED | 에뮬레이터에 지문이 없어 화면이 나오지 않음. S24+에서 확인 필요 |
| 실기기에서의 결합(StrongBox)과 걸리는 시간 | NOT TESTED | S24+에서 확인 필요 |
| TalkBack 읽기, 화면 회전, 어두운 테마 | NOT TESTED | |
| 설치된 앱 권한: 디버그와 릴리스 모두 INTERNET 없음, 밖으로 열린 구성 요소는 실행 화면뿐(디버그는 기술 검증 화면 추가) | PASS (PC) | aapt2로 APK 확인 |

## 화면 2단계: 비밀번호 항목 (2026-12-12)

에뮬레이터 확인은 실기기 통과가 아니다. 넣은 값은 모두 가짜다.

| 항목 | 상태 | 근거 |
|---|---|---|
| 세션: 항목 저장, 고치기와 이전 비밀번호 보관, 즐겨찾기, 휴지통, 되살리기, 카드 확인과 비밀번호 재설정 뒤에도 항목 유지 | PASS (PC) | `VaultSessionTest` 20개. 전체 120개, 실패 0, 건너뜀 0 |
| 추가(종류 고르기), 저장, 보기(가림과 보기), 고치기, 고친 내용 버리기 확인, 검색, 즐겨찾기 거르기, 휴지통 보내기와 되살리기 | 에뮬레이터에서 확인 | Android 17 에뮬레이터, 화면 글자와 화면 사진 |
| 고치는 중에 앱을 나가면 잠기고 저장하지 않은 내용은 버려짐 | 에뮬레이터에서 확인 | 다시 열어 비밀번호가 그대로인 것 확인 |
| 키보드가 떠도 저장 버튼까지 스크롤로 닿음, 화면을 옮기면 키보드가 내려감 | 에뮬레이터에서 확인 | 화면 사진 |
| 키보드 학습 차단 요청이 전달됨 | 에뮬레이터에서 확인(Gboard 시크릿 표시) | 삼성 키보드는 NOT TESTED |
| 복사 뒤 30초 지우기 | NOT TESTED | 복사 안내 문구가 뜨는 것만 확인. 실제로 비워지는지는 실기기에서 확인 필요 |
| 시스템 로그에 넣은 값이 남지 않음 | 에뮬레이터에서 확인 | 넣은 아이디와 비밀번호 문자열로 logcat 검색, 앱에서 나온 줄 없음 |
| 한글 입력, TalkBack, 글자 200%에서의 항목 화면, 항목이 많을 때의 속도 | NOT TESTED | |
