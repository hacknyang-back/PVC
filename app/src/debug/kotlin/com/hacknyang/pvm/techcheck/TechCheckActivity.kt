package com.hacknyang.pvm.techcheck

import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.provider.OpenableColumns
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.hacknyang.pvm.backup.BackupFormatException
import com.hacknyang.pvm.backup.KdbxBackup
import com.hacknyang.pvm.crypto.Aead
import com.hacknyang.pvm.crypto.Argon2Params
import com.hacknyang.pvm.crypto.Kdf
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultData
import com.hacknyang.pvm.domain.VaultDataCodec
import com.hacknyang.pvm.domain.VaultItem
import android.content.pm.PackageManager
import com.hacknyang.pvm.keys.KeystoreBioKey
import com.hacknyang.pvm.keys.KeystoreDeviceKey
import com.hacknyang.pvm.lock.AttemptThrottle
import com.hacknyang.pvm.lock.LockStateStore
import com.hacknyang.pvm.policy.RecoveryCode
import com.hacknyang.pvm.vault.DeviceKeyUnavailableException
import com.hacknyang.pvm.vault.SlotType
import com.hacknyang.pvm.vault.UnlockedVault
import com.hacknyang.pvm.vault.VaultCorruptException
import com.hacknyang.pvm.vault.VaultCrypto
import com.hacknyang.pvm.vault.VaultFormat
import com.hacknyang.pvm.vault.VaultStore
import com.hacknyang.pvm.vault.WrongSecretException
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher

/**
 * On-device runner for the parts of the 4.1 technical check that a PC cannot do: real Keystore and
 * fingerprint, Argon2id time and memory, document providers. Synthetic data only. Debug builds only.
 *
 * This screen deliberately has no FLAG_SECURE so results can be captured as evidence. Results also
 * go to Logcat under the tag PVM-TECHCHECK; no secret, synthetic or not, is written there.
 */
class TechCheckActivity : FragmentActivity() {
    private companion object {
        const val TAG = "PVM-TECHCHECK"
        const val REQUEST_CREATE = 1
        const val REQUEST_OPEN = 2
        const val SYNTHETIC_PASSWORD = "40718263"
    }

    private lateinit var log: TextView
    private val worker = Executors.newSingleThreadExecutor()
    private val dir: File by lazy { File(noBackupFilesDir, "techcheck").apply { mkdirs() } }
    private val store: VaultStore by lazy { VaultStore(dir) }
    private val codeFile: File by lazy { File(dir, "synthetic-recovery-code.txt") }
    private val lockStore: LockStateStore by lazy { LockStateStore(File(noBackupFilesDir, "techcheck-lock")) }

    /** Held only between "open" and the next action; this is a test screen, not the lock model. */
    private var unlocked: UnlockedVault? = null
    private var pendingBackup: File? = null
    private var pendingSha256: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 48) }
        fun button(label: String, action: () -> Unit) = column.addView(
            Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() } },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        button("1. 기기 정보") { deviceInfo() }
        button("2. 표준 벡터와 금고 자체 점검 (a)") { background("selftest") { selfTest() } }
        button("3. Argon2id 시간과 메모리 측정 (h)") { background("argon2") { argonBenchmark() } }
        button("4. 시험용 금고 새로 만들기") { background("create") { createVault() } }
        button("5. 금고 비밀번호로 열기 (d)") { background("open-pw") { openWithSecret(SlotType.PW) } }
        button("6. 복구 카드 암호로 열기 (d)") { background("open-rk") { openWithSecret(SlotType.RK) } }
        button("7. 지문 등록: bio 슬롯 만들기 (d)") { enrolBio() }
        button("8. 지문으로 열기 (d)") { openWithBio() }
        button("9. 죽은 bio 슬롯 지우기 (열린 상태에서)") { background("remove-bio") { removeBio() } }
        button("10. 백업 파일 만들어 저장 위치 고르기 (g)") { background("backup") { startBackup() } }
        button("11. 백업 파일 골라 복구 연습 (g)") { pickBackup() }
        button("12. 시험용 복구 암호 보기 (KeePassDX 입력용)") { showCode() }
        button("13. 기기 키 만들고 금고 비밀번호에 결합 (열린 상태에서) (d2)") { background("bind") { bindDevice() } }
        button("14. 기기 키 지우기: 분실 상황 재현 (d2)") { background("lose-key") { loseDeviceKey() } }
        button("15. 복구 카드로 연 뒤 새 기기 키로 다시 결합 (d2)") { background("rebind") { bindDevice() } }
        button("16. 틀린 비밀번호 넣기: 대기 시간 확인 (l)") { background("throttle") { wrongAttempt() } }
        log = TextView(this).apply { textSize = 13f; setTextIsSelectable(true) }
        column.addView(log)
        setContentView(ScrollView(this).apply { addView(column) })
        say("합성 데이터만 쓰는 기술 검증 화면입니다. 실제 비밀번호를 넣지 마세요.")
    }

    private fun say(line: String) {
        Log.i(TAG, line)
        runOnUiThread { log.append(line + "\n") }
    }

    private fun background(name: String, block: () -> Unit) {
        worker.execute {
            try {
                block()
            } catch (t: Throwable) {
                say("[$name] FAIL: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    // --- 1 ---

    private fun deviceInfo() {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        val strong = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        val weak = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        say("[device] ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}")
        say("[device] RAM total ${mem.totalMem / (1024 * 1024)} MiB, avail ${mem.availMem / (1024 * 1024)} MiB, app heap class ${am.memoryClass} MiB, large ${am.largeMemoryClass} MiB, lowRam=${am.isLowRamDevice}")
        say("[device] BIOMETRIC_STRONG=${describe(strong)}, BIOMETRIC_WEAK=${describe(weak)}")
        say("[device] AES-GCM provider: ${Cipher.getInstance("AES/GCM/NoPadding").provider.name}")
        say("[device] StrongBox feature declared: ${packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)}")
    }

    private fun describe(code: Int) = when (code) {
        BiometricManager.BIOMETRIC_SUCCESS -> "available"
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "none enrolled"
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "no hardware"
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "hardware unavailable"
        else -> "code $code"
    }

    // --- 2 ---

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun check(name: String, ok: Boolean) = say("[selftest] ${if (ok) "PASS" else "FAIL"} $name")

    private fun selfTest() {
        check(
            "AES-256-GCM test case 16",
            Aead.seal(
                hex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308"),
                hex("cafebabefacedbaddecaf888"),
                hex("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39"),
                hex("feedfacedeadbeeffeedfacedeadbeefabaddad2"),
            ).contentEquals(
                hex("522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f66276fc6ece0f4e1768cddf8853bb2d551b"),
            ),
        )
        check(
            "HKDF-SHA256 RFC 5869 A.1",
            Kdf.hkdfSha256(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42)
                .contentEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")),
        )
        check(
            "Argon2id reference vector (64 MiB, t=2, p=1)",
            Kdf.argon2id("password".toByteArray(), "somesalt".toByteArray(), Argon2Params(65536, 2, 1))
                .contentEquals(hex("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7")),
        )
        val small = Argon2Params(19 * 1024, 2, 1)
        val code = RecoveryCode.generate()
        val sealed = VaultCrypto.create(SYNTHETIC_PASSWORD.toByteArray(), RecoveryCode.toKdfInput(code), "x".toByteArray(), small, small)
        val parsed = VaultFormat.parse(sealed.fileBytes)
        check("vault opens with password", VaultCrypto.openWithSecret(parsed, SlotType.PW, SYNTHETIC_PASSWORD.toByteArray()).body.contentEquals("x".toByteArray()))
        check("vault opens with recovery code", VaultCrypto.openWithSecret(parsed, SlotType.RK, RecoveryCode.toKdfInput(code)).body.contentEquals("x".toByteArray()))
        check("wrong password refused", runCatching { VaultCrypto.openWithSecret(parsed, SlotType.PW, "40718264".toByteArray()) }.exceptionOrNull() is WrongSecretException)
        val tampered = sealed.fileBytes.copyOf().also { it[it.size - 40] = (it[it.size - 40].toInt() xor 1).toByte() }
        check("accidental damage caught before unlock", runCatching { VaultFormat.parse(tampered) }.isFailure)
        val fixed = tampered.copyOfRange(0, tampered.size - 32).let { it + MessageDigest.getInstance("SHA-256").digest(it) }
        check("modified body refused by authentication", runCatching { VaultCrypto.openWithSecret(VaultFormat.parse(fixed), SlotType.PW, SYNTHETIC_PASSWORD.toByteArray()) }.exceptionOrNull() is VaultCorruptException)
        val kdbx = KdbxBackup.create(code, parsed.header.vaultId, 1, syntheticItems(), Instant.now())
        check("KDBX round trip on this device", KdbxBackup.read(kdbx, code).items.size == syntheticItems().size)
        check("KDBX wrong code refused", runCatching { KdbxBackup.read(kdbx, RecoveryCode.generate()) }.exceptionOrNull() is BackupFormatException)
        say("[selftest] done")
    }

    // --- 3 ---

    private fun argonBenchmark() {
        val secret = SYNTHETIC_PASSWORD.toByteArray()
        val salt = ByteArray(16) { 1 }
        for (params in listOf(Argon2Params(19 * 1024, 2, 1), Argon2Params(46 * 1024, 2, 1), Argon2Params(64 * 1024, 3, 1), Argon2Params(128 * 1024, 3, 1))) {
            val label = "m=${params.memoryKiB / 1024}MiB t=${params.iterations} p=${params.parallelism}"
            try {
                val times = LongArray(4) {
                    val start = System.nanoTime()
                    Kdf.argon2id(secret, salt, params)
                    (System.nanoTime() - start) / 1_000_000
                }
                val runtime = Runtime.getRuntime()
                say("[argon2] $label: first ${times[0]} ms, then ${times.drop(1).joinToString()} ms; java heap used ${(runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)} of max ${runtime.maxMemory() / (1024 * 1024)} MiB, native ${Debug.getNativeHeapAllocatedSize() / (1024 * 1024)} MiB")
            } catch (e: OutOfMemoryError) {
                say("[argon2] $label: OUT OF MEMORY (java heap max ${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MiB)")
            }
        }
        say("[argon2] done")
    }

    // --- 4 to 6 ---

    private fun syntheticItems(): List<VaultItem> {
        val t = Instant.parse("2026-01-05T09:00:00Z")
        return listOf(
            VaultItem(UUID.randomUUID(), ItemKind.LOGIN, "가짜은행 (시험용)", "test-user-01", "Synthetic!Pass-0001", "https://bank.example", "합성 데이터", true, t, t),
            VaultItem(UUID.randomUUID(), ItemKind.LIFE, "현관문 (시험용)", password = "2580#1379", createdAt = t, modifiedAt = t),
            VaultItem(UUID.randomUUID(), ItemKind.NOTE, "비밀 메모 (시험용)", notes = "첫 줄\n둘째 줄", createdAt = t, modifiedAt = t),
        )
    }

    /** Vault ID of the test vault on disk, or null when there is none. */
    private fun testVaultId(): ByteArray? =
        runCatching { VaultFormat.parse(store.current.readBytes()).header.vaultId }.getOrNull()

    private fun createVault() {
        val code = RecoveryCode.generate()
        val data = VaultData(dataRevision = 1, recoveryCode = code, recoveryCodeConfirmed = false, items = syntheticItems())
        val start = System.nanoTime()
        val sealed = VaultCrypto.create(SYNTHETIC_PASSWORD.toByteArray(), RecoveryCode.toKdfInput(code), VaultDataCodec.encode(data), Argon2Params.DEFAULT, Argon2Params.DEFAULT)
        // Only the keys of this test vault: the real app's vault on the same phone keeps its keys.
        testVaultId()?.let { old ->
            KeystoreBioKey.delete(KeystoreBioKey.aliasFor(old))
            KeystoreDeviceKey.aliasesFor(old).forEach(KeystoreDeviceKey::delete)
        }
        dir.listFiles()?.forEach { it.delete() }
        store.commit(sealed.fileBytes)
        codeFile.writeText(code)
        unlocked = sealed.state
        say("[create] new synthetic vault with pw and rk slots in ${(System.nanoTime() - start) / 1_000_000} ms, file ${store.current.length()} bytes, 3 items")
    }

    private fun openWithSecret(type: SlotType) {
        val secret = if (type == SlotType.PW) SYNTHETIC_PASSWORD.toByteArray() else RecoveryCode.toKdfInput(codeFile.readText().trim())
        val start = System.nanoTime()
        val opened = try {
            store.open { parsed ->
                if (type == SlotType.PW) {
                    VaultCrypto.openWithPassword(parsed, secret, KeystoreDeviceKey.aliasesFor(parsed.header.vaultId).map(KeystoreDeviceKey::binder)).vault
                } else {
                    VaultCrypto.openWithSecret(parsed, type, secret)
                }
            }
        } catch (e: DeviceKeyUnavailableException) {
            return say("[open-${type.label}] 기기 키를 쓸 수 없어 비밀번호만으로는 열리지 않습니다. 6번(복구 카드)으로 여세요. (${e.cause?.javaClass?.simpleName ?: "키 없음"})")
        }
        unlocked = opened.vault
        lockStore.save(AttemptThrottle.unlockedOtherwise(lockStore.load()))
        val data = VaultDataCodec.decode(opened.vault.body)
        say("[open-${type.label}] opened in ${(System.nanoTime() - start) / 1_000_000} ms: ${data.items.size} items, data revision ${data.dataRevision}, file revision ${opened.vault.header.fileRevision}, slots ${opened.vault.header.slots.joinToString { it.type.label }}, pw device bound=${opened.vault.header.slot(SlotType.PW)?.deviceBound}, fellBack=${opened.recoveredFromPrevious}")
    }

    // --- 13 to 16 ---

    /**
     * Makes a new device key and rebuilds the pw slot on it. From an unbound vault this is "switch
     * binding on" (new data key); after a lost key it is "bind again" (same data key, new pw slot).
     */
    private fun bindDevice() {
        val state = unlocked ?: return say("[bind] 먼저 5번이나 6번으로 금고를 여세요")
        val vaultId = state.header.vaultId
        val alias = KeystoreDeviceKey.newAlias(vaultId)
        val level = KeystoreDeviceKey.create(alias)
        val binder = KeystoreDeviceKey.binder(alias)
        val macTimes = LongArray(5) {
            val start = System.nanoTime()
            binder.mac(ByteArray(45))
            (System.nanoTime() - start) / 1_000_000
        }
        val stable = binder.mac(ByteArray(45) { 7 }).contentEquals(binder.mac(ByteArray(45) { 7 }))
        say("[bind] device key created, security level reported by system: $level, HMAC ${macTimes.joinToString()} ms, deterministic=$stable")
        val password = SYNTHETIC_PASSWORD.toByteArray()
        val wasBound = state.header.slot(SlotType.PW)?.deviceBound == true
        val sealed = if (wasBound) {
            VaultCrypto.changePassword(state, password, Argon2Params.DEFAULT, binder = binder)
        } else {
            val code = VaultDataCodec.decode(state.body).recoveryCode
            VaultCrypto.rotateDek(state, password, RecoveryCode.toKdfInput(code), state.body, Argon2Params.DEFAULT, Argon2Params.DEFAULT, binder = binder)
        }
        store.commitKeyChange(sealed.fileBytes) { VaultCrypto.openWithSecret(it, SlotType.PW, password, binder) }
        // Only now, with the new file written and opened again, are older keys removed.
        KeystoreDeviceKey.deleteOthers(vaultId, keep = alias)
        unlocked = sealed.state
        say("[bind] ${if (wasBound) "pw slot rebuilt on the new key" else "binding switched on with a new data key"}; slots ${sealed.state.header.slots.joinToString { it.type.label }} (bio slot is dropped by a data key change), device keys for this vault: ${KeystoreDeviceKey.aliasesFor(vaultId).size}")
        val parsed = VaultFormat.parse(store.current.readBytes())
        val withoutKey = runCatching { VaultCrypto.openWithSecret(parsed, SlotType.PW, password) }.exceptionOrNull()
        say("[bind] right password without the device key: ${if (withoutKey is DeviceKeyUnavailableException) "refused" else "FAIL ($withoutKey)"}")
    }

    private fun loseDeviceKey() {
        val mine = testVaultId()?.let(KeystoreDeviceKey::aliasesFor) ?: emptyList()
        val count = mine.size
        mine.forEach(KeystoreDeviceKey::delete)
        unlocked = null
        say("[lose-key] $count device key(s) deleted and vault locked. Now 5번 must refuse and 6번 must open; then 15번 binds again.")
    }

    private fun wrongAttempt() {
        val now = System.currentTimeMillis()
        when (val gate = AttemptThrottle.gate(lockStore.load(), now)) {
            is AttemptThrottle.Gate.Wait -> {
                lockStore.save(gate.state)
                say("[throttle] 기다려야 합니다: ${gate.remainingMs / 1000}초 남음 (연속 실패 ${gate.state.consecutiveFailures}회)")
            }
            AttemptThrottle.Gate.Open -> {
                val booked = AttemptThrottle.begin(lockStore.load(), now)
                lockStore.save(booked)
                val parsed = VaultFormat.parse(store.current.readBytes())
                val result = runCatching {
                    VaultCrypto.openWithPassword(parsed, "40718264".toByteArray(), KeystoreDeviceKey.aliasesFor(parsed.header.vaultId).map(KeystoreDeviceKey::binder))
                }.exceptionOrNull()
                if (result !is WrongSecretException) {
                    lockStore.save(AttemptThrottle.refund(booked))
                    return say("[throttle] not counted: ${result?.javaClass?.simpleName}")
                }
                say("[throttle] 틀린 비밀번호 ${booked.consecutiveFailures}회째, 다음 시도까지 ${AttemptThrottle.waitAfter(booked.consecutiveFailures) / 1000}초. 금고 파일은 그대로: ${store.current.exists()}")
            }
        }
    }

    // --- 7 to 9 ---

    private fun prompt(title: String, cipher: Cipher, onSuccess: (Cipher) -> Unit) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authenticated = result.cryptoObject?.cipher
                if (authenticated == null) say("[bio] FAIL: success callback without a crypto object") else background("bio") { onSuccess(authenticated) }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = say("[bio] prompt error $errorCode: $errString")
            override fun onAuthenticationFailed() = say("[bio] not recognised, prompt stays open")
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setNegativeButtonText("취소")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    private fun enrolBio() {
        val state = unlocked ?: return say("[bio] 먼저 5번이나 6번으로 금고를 여세요")
        val alias = KeystoreBioKey.aliasFor(state.header.vaultId)
        try {
            KeystoreBioKey.create(alias)
        } catch (e: Exception) {
            return say("[bio] key creation failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        // Using the key without authentication must be impossible.
        val bypass = runCatching {
            (KeystoreBioKey.encryptCipher(alias) as KeystoreBioKey.CipherResult.Ready).cipher.doFinal(ByteArray(32))
        }
        say("[bio] use without authentication: ${if (bypass.isSuccess) "FAIL, the key worked" else "refused (${bypass.exceptionOrNull()?.javaClass?.simpleName})"}")
        when (val result = KeystoreBioKey.encryptCipher(alias)) {
            is KeystoreBioKey.CipherResult.Ready -> prompt("지문 등록 (시험)", result.cipher) { cipher ->
                val sealed = VaultCrypto.setBioSlot(state, KeystoreBioKey.AuthenticatedWrapper(cipher))
                store.commit(sealed.fileBytes)
                unlocked = sealed.state
                say("[bio] slot created and saved, slots ${sealed.state.header.slots.joinToString { it.type.label }}")
            }
            else -> say("[bio] cipher not available right after creation: $result")
        }
    }

    private fun openWithBio() {
        val parsed = try {
            store.startupCheck()
            VaultFormat.parse(store.current.readBytes())
        } catch (e: Exception) {
            return say("[bio] no vault: ${e.javaClass.simpleName}")
        }
        val slot = parsed.header.slot(SlotType.BIO) ?: return say("[bio] this vault has no bio slot")
        val alias = KeystoreBioKey.aliasFor(parsed.header.vaultId)
        when (val result = KeystoreBioKey.decryptCipher(alias, slot.nonce)) {
            KeystoreBioKey.CipherResult.Missing -> say("[bio] Keystore key is missing: slot is dead, use password or card (ADR-002)")
            KeystoreBioKey.CipherResult.Invalidated -> say("[bio] Keystore key was invalidated (new fingerprint or lock change): slot is dead, use password or card")
            is KeystoreBioKey.CipherResult.Ready -> {
                val start = System.nanoTime()
                prompt("지문으로 열기 (시험)", result.cipher) { cipher ->
                    val vault = VaultCrypto.openWithBio(parsed, KeystoreBioKey.AuthenticatedWrapper(cipher))
                    unlocked = vault
                    say("[bio] opened with fingerprint, ${VaultDataCodec.decode(vault.body).items.size} items, ${(System.nanoTime() - start) / 1_000_000} ms including the prompt")
                }
            }
        }
    }

    private fun removeBio() {
        val state = unlocked ?: return say("[remove-bio] 먼저 5번이나 6번으로 금고를 여세요")
        val sealed = VaultCrypto.removeBioSlot(state)
        store.commit(sealed.fileBytes)
        unlocked = sealed.state
        KeystoreBioKey.delete(KeystoreBioKey.aliasFor(state.header.vaultId))
        say("[remove-bio] slot removed, Keystore key deleted, slots ${sealed.state.header.slots.joinToString { it.type.label }}")
    }

    // --- 10 to 12 ---

    private fun startBackup() {
        val state = unlocked ?: return say("[backup] 먼저 금고를 여세요")
        val data = VaultDataCodec.decode(state.body)
        val start = System.nanoTime()
        val bytes = KdbxBackup.create(data.recoveryCode, state.header.vaultId, data.dataRevision, data.items, Instant.now())
        val verified = KdbxBackup.read(bytes, data.recoveryCode)
        check(verified.items.size == data.items.size) { "verification item count mismatch" }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val temp = File(dir, "backup.tmp.kdbx").apply { writeBytes(bytes) }
        pendingBackup = temp
        pendingSha256 = sha
        say("[backup] created and verified in ${(System.nanoTime() - start) / 1_000_000} ms, ${bytes.size} bytes, sha256 ${sha.take(16)}…")
        // From here on only encrypted bytes are handled; the vault could lock without breaking this.
        unlocked = null
        val name = "금고냥-백업-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".kdbx"
        runOnUiThread {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_TITLE, name)
                },
                REQUEST_CREATE,
            )
        }
    }

    private fun pickBackup() {
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" },
            REQUEST_OPEN,
        )
    }

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "(이름 없음)"

    @Deprecated("Plain result API keeps this test screen free of extra dependencies")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        when (requestCode) {
            REQUEST_CREATE -> background("backup") {
                val temp = pendingBackup
                try {
                    if (resultCode != RESULT_OK || uri == null || temp == null) return@background say("[backup] cancelled, nothing written")
                    contentResolver.openOutputStream(uri, "w")!!.use { out -> temp.inputStream().use { it.copyTo(out) } }
                    say("[backup] written to \"${displayName(uri)}\" via ${uri.authority}")
                    val readBack = runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
                    val sha = readBack.getOrNull()?.let { b -> MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) } }
                    say(
                        when {
                            sha == null -> "[backup] read back not possible (${readBack.exceptionOrNull()?.javaClass?.simpleName}): provider limit"
                            sha == pendingSha256 -> "[backup] read back matches byte for byte: saved on device confirmed (cloud upload cannot be confirmed by the app)"
                            else -> "[backup] FAIL: read back differs from what was written"
                        },
                    )
                } finally {
                    temp?.delete()
                    pendingBackup = null
                    say("[backup] temp file removed: ${temp?.exists() == false}")
                }
            }
            REQUEST_OPEN -> background("drill") {
                if (resultCode != RESULT_OK || uri == null) return@background say("[drill] cancelled")
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                try {
                    val preview = KdbxBackup.read(bytes, codeFile.readText().trim())
                    say("[drill] \"${displayName(uri)}\": backup made ${preview.createdAt}, data revision ${preview.dataRevision}, ${preview.activeCount} items, ${preview.trashedCount} in trash, unsupported: ${preview.unsupported.ifEmpty { listOf("없음") }.joinToString("; ")}")
                } catch (e: BackupFormatException) {
                    say("[drill] refused: ${e.reason}")
                }
            }
        }
    }

    private fun showCode() {
        // Shown on screen only, never logged. It protects synthetic data and nothing else.
        val code = runCatching { codeFile.readText().trim() }.getOrNull() ?: return say("[code] 먼저 4번으로 금고를 만드세요")
        runOnUiThread { log.append("[code] 시험용 복구 암호: $code\n") }
    }
}
