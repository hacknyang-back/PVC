package com.hacknyang.pvm.keys

import com.hacknyang.pvm.session.DeviceKeyring
import com.hacknyang.pvm.vault.DeviceBinder

/** [DeviceKeyring] on the Android Keystore. */
object KeystoreKeyring : DeviceKeyring {
    override fun create(vaultId: ByteArray): DeviceKeyring.NewKey {
        val alias = KeystoreDeviceKey.newAlias(vaultId)
        KeystoreDeviceKey.create(alias)
        return DeviceKeyring.NewKey(alias, KeystoreDeviceKey.binder(alias))
    }

    override fun binders(vaultId: ByteArray): List<DeviceBinder> =
        KeystoreDeviceKey.aliasesFor(vaultId).map(KeystoreDeviceKey::binder)

    override fun delete(alias: String) = KeystoreDeviceKey.delete(alias)

    override fun aliases(vaultId: ByteArray): List<String> = KeystoreDeviceKey.aliasesFor(vaultId)
}
