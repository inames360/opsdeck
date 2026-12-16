package com.opsdeck.app.model

import com.jcraft.jsch.SignatureEdDSA
import org.junit.Test

class SshCryptoTest {
    @Test
    fun `Android Ed25519 signer has its required crypto implementation`() {
        val signer = Class.forName("com.jcraft.jsch.bc.SignatureEd25519")
            .getDeclaredConstructor().newInstance() as SignatureEdDSA
        signer.init()
    }
}
