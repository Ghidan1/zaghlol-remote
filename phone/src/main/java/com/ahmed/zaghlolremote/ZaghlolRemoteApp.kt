package com.ahmed.zaghlolremote

import android.app.Application
import com.ahmed.zaghlolremote.atv.AtvCertificateStore

/**
 * Registers the full Bouncy Castle provider at startup (see
 * AtvCertificateStore.ensureProvider): stock Android ships a stripped-down
 * "BC" provider that cannot sign with SHA256withRSA, which blocked
 * pairing-certificate creation on first run ("cannot create signer: no
 * such algorithm: SHA256WITHRSA for provider BC").
 */
class ZaghlolRemoteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AtvCertificateStore.ensureProvider()
    }
}
