package com.ahmed.zaghlolremote

import android.app.Application
import com.ahmed.zaghlolremote.atv.AtvCertificateStore
import com.ahmed.zaghlolremote.diag.DiagLog

/**
 * Registers the full Bouncy Castle provider at startup (see
 * AtvCertificateStore.ensureProvider): stock Android ships a stripped-down
 * "BC" provider that cannot sign with SHA256withRSA, which blocked
 * pairing-certificate creation on first run ("cannot create signer: no
 * such algorithm: SHA256WITHRSA for provider BC").
 *
 * Also starts the diagnostics log (DiagLog) so the session timeline is
 * recorded from the very first run.
 */
class ZaghlolRemoteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
        AtvCertificateStore.ensureProvider()
    }
}
