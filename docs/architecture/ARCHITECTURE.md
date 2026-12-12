# 구조, 암호, 금고 파일 명세

기준: 마스터 개발 지시서 v2.3의 2.2, 2.3, 3.5와 `DECISIONS.md`의 ADR-001~008, ADR-014~019.
상태: 4.1 검증용 초안. 검증 결과에 따라 바뀌면 이 문서와 포맷 버전을 함께 고친다.

## 1. 패키지 경계
단일 Gradle 모듈에서 시작하되 아래 경계를 지킨다. `core`는 Android에 의존하지 않는 순수 Kotlin이며 JVM 단위 테스트로 검증한다.

| 패키지 | 책임 | Android 의존 |
|---|---|---|
| crypto-keys | Argon2id, HKDF, AES-GCM, 슬롯 래핑, 난수 | 없음 (bio 슬롯의 Keystore 부분만 앱 쪽) |
| vault-storage | 금고 파일 형식, 파서 상한, 원자적 저장, 시작 시 점검 | 없음 |
| backup-restore | KDBX 생성과 읽기, 필드 매핑, 복구 미리보기 | 없음 (SAF 부분만 앱 쪽) |
| security-policy | 금고 비밀번호 정책, 비상 복구 암호 형식과 검사 숫자, 비밀번호 생성과 점검 | 없음 |
| domain | 항목, 휴지통, 이력, 리비전 규칙 | 없음 |
| ui | Compose 화면. 암호화를 직접 하지 않는다 | 있음 |

## 2. 키 구조
```
금고 비밀번호 ─Argon2id(salt_pw)─▶ HKDF(pvm/v1/kek/pw) ─▶ KEK_pw ─┐
비상 복구 암호 ─Argon2id(salt_rk)─▶ HKDF(pvm/v1/kek/rk) ─▶ KEK_rk ─┼─ AES-256-GCM wrap ─▶ DEK ─ AES-256-GCM ─▶ 본문
생체 ─BiometricPrompt─▶ Keystore AES-GCM 키 ──────────────────────┘
```
- DEK: 256비트 무작위. 본문 암호화에만 쓴다.
- KEK: `HKDF-SHA256(ikm = Argon2id 출력 32바이트, salt = 금고 ID, info = 용도 라벨)`의 32바이트.
- 슬롯 래핑: AES-256-GCM, 96비트 무작위 nonce, `AAD = "pvm/v1/slot" || 금고 ID || 포맷 버전 || 슬롯 종류`.
- 본문: AES-256-GCM, 저장할 때마다 새 96비트 무작위 nonce, `AAD = 헤더 전체 바이트`.
- pw 슬롯은 복구 카드 확인 뒤 기기 키에 결합한다(ADR-016). 결합된 슬롯의 KEK는
  `HKDF(ikm = Argon2id 출력 || HMAC-SHA256_기기키("pvm/v1/device" || Argon2id 출력), salt = 금고 ID, info = "pvm/v1/kek/pw+device")`다.
  기기 키는 Android Keystore의 내보낼 수 없는 HMAC 키이며 StrongBox 우선, 없으면 TEE다. 결합 전(금고 생성 직후)의 pw 슬롯은 위 그림대로다.
- rk 슬롯은 기기 키에 결합하지 않는다. 기기 키가 사라졌을 때의 유일한 길이기 때문이다.
- rk 슬롯의 KDF 입력은 카드의 정규 문자열이다(ADR-007).
- 알고리즘 식별자와 교체 규칙은 ADR-018을 따른다.

## 3. 금고 파일 형식 (포맷 버전 1)
모든 정수는 빅 엔디언이다.

```
헤더 (평문, 본문 AEAD의 AAD)
  magic            8바이트  "PVMVAULT"
  formatVersion    u16
  headerLength     u32      magic부터 헤더 끝까지의 바이트 수
  cipherSuite      u8       1 = AES-256-GCM, HKDF-SHA256, SHA-256 꼬리표. 다른 값은 거부 (ADR-018)
  vaultId          16바이트 무작위
  fileRevision     u64      커밋마다 1 증가 (ADR-003)
  slotCount        u8       1..3, 종류별 최대 1개
  slots[slotCount]
    type           u8       1=pw, 2=rk, 3=bio
    kdf            u8       1=Argon2id (pw, rk), 2=Argon2id + 기기 키 (pw만), 0=없음 (bio)
    saltLength     u8       pw, rk는 16. bio는 0
    salt           saltLength바이트
    memoryKiB      u32      bio는 0
    iterations     u32      bio는 0
    parallelism    u8       bio는 0
    nonce          12바이트
    wrappedDek     48바이트 암호문 32 + 태그 16
본문
  bodyNonce        12바이트
  bodyLength       u32      암호문과 태그의 길이
  bodyCiphertext   bodyLength바이트
꼬리표
  checksum         32바이트  앞의 모든 바이트의 SHA-256. 우연한 손상 감지용이며 보안 장치가 아니다 (ADR-014)
```

본문 평문에는 데이터 리비전, 항목, 휴지통, 이력, 비상 복구 암호(정규 문자열), 백업 시도와 백업 기록이 들어간다. 본문은 압축하지 않는다.

## 4. 파서 상한
상한 밖이면 열지 않고 손상으로 처리한다. 파일은 지우지 않는다.

| 항목 | 허용 범위 |
|---|---|
| 파일 크기 | 64MiB 이하 |
| 슬롯 수 | 1~3, 같은 종류 중복 금지 |
| Argon2id 메모리 | 19MiB 이상 256MiB 이하 |
| Argon2id 반복 | 2 이상 10 이하 |
| Argon2id 병렬 | 1 이상 4 이하 |
| salt 길이 | pw, rk는 정확히 16 |
| cipherSuite | 1만 허용 |
| kdf 식별자 | pw는 1 또는 2, rk는 1, bio는 0. 그 밖은 거부 |
| 본문 길이 | 헤더 뒤, 꼬리표 앞의 남은 바이트와 정확히 일치 |
| 꼬리표 | SHA-256이 일치해야 함 |

Argon2id 하한은 OWASP 권장 최소(19MiB, t=2, p=1)다. 새로 만드는 슬롯의 초기 후보는 64MiB, t=3, p=1이며 실기기 측정(4.1 h)으로 확정한다.

## 5. 저장과 시작 시 점검
파일: 현재본, 직전 정상본, (복구로 교체된 경우) 이전 금고 보관본 최대 1개. 모두 `noBackupFilesDir`에 둔다.

저장 순서:
1. 단일 스레드로 직렬화한다.
2. 파일 리비전을 1 올리고 본문 전체를 새 nonce로 다시 암호화한다.
3. 임시 파일에 쓰고 fsync한다.
4. 현재본을 직전 정상본으로 옮기고 임시 파일을 현재본으로 원자적으로 교체한다.
5. 교체가 끝난 뒤에만 "저장됨"으로 표시한다.

시작 시:
1. 현재본의 꼬리표, 형식, 상한을 확인한다. 잠금 해제 때 본문 인증까지 확인한다.
2. 현재본이 없거나 인증에 실패하면 직전 정상본으로 열고 사용자에게 알린다. 손상본은 지우지 않고 격리 보관한다.
3. 현재본과 직전본을 확인한 뒤에만 남은 임시 파일을 정리한다.

키 변경 뒤에는 새 파일을 다시 열어 검증하고, 직전 정상본을 새 파일의 사본으로 교체한다. 이전 비밀번호로 열리는 내부 사본을 남기지 않기 위해서다.

## 6. 별도 파일 (비밀 아님)
| 파일 | 내용 | 사라지면 |
|---|---|---|
| 설정 | 글자 크기 등 | 기본값으로 돌아간다 |
| 잠금 상태 (ADR-006, ADR-017) | 연속 실패 횟수, 대기 기준 시각, 아직 보여 주지 않은 실패 수, 최근 실패 시각 20건 | 대기와 실패 기록이 초기화된다 |

## 7. Keystore 키
| 키 | 이름 | 용도 | 사라지면 |
|---|---|---|---|
| 기기 키 (ADR-016) | `pvm.device.<금고 ID>.<무작위>` | pw 슬롯 KEK에 섞는 HMAC. 사용자 인증 없음 | 금고 비밀번호로 열 수 없다. 복구 카드로 열고 다시 결합한다 |
| 지문 키 | `pvm.bio.<금고 ID>` | bio 슬롯 래핑. 매번 Class 3 생체인증 | bio 슬롯만 죽는다(ADR-002) |
| 백업 대기 기록 (ADR-004) | 시도 ID, 저장 시각, 위치 표시 이름, 다시 읽기 결과 | 그 백업이 "확인 안 됨"으로 남는다 |
