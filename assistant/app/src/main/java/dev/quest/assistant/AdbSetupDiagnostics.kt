package dev.quest.assistant

/** User-visible diagnostic categories, without exception messages or pairing secrets. */
internal class AdbSetupFailure(val stage:String,cause:Throwable):Exception(stage,cause)
internal object AdbSetupDiagnostics{
    fun describe(error:Throwable):String{
        val chain=generateSequence(error){it.cause?.takeUnless{c->c===it}}.take(10).toList()
        val stage=chain.filterIsInstance<AdbSetupFailure>().firstOrNull()?.stage?:"SETUP"
        val root=chain.last()
        val reason=when{
            chain.any{it is java.net.ConnectException}->"Connection refused. Check that the pairing-code dialog is still open and the port belongs to that dialog."
            chain.any{it is java.net.SocketTimeoutException}->"The headset did not respond in time. Open a fresh pairing-code dialog."
            chain.any{it is javax.net.ssl.SSLException}->"TLS exchange failed."
            chain.any{it is LinkageError}->"A required cryptography component could not load."
            chain.any{it is java.security.GeneralSecurityException}->"Cryptographic initialization failed."
            chain.any{it is java.io.EOFException}->"The headset closed the connection."
            stage=="SPAKE2"||stage=="PEER_INFO"->"Pairing exchange rejected or disconnected. This can mean an incorrect code or a protocol compatibility problem."
            else->"Setup operation failed."
        }
        val type=root.javaClass.simpleName.take(70).filter{it.isLetterOrDigit()||it=='_'}
        return "Failed [$stage / $type]. $reason"
    }
}
