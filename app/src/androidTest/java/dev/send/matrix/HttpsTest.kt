package dev.send.matrix

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder

/**
 * The SDK reaches a server over HTTPS. The local Synapse is plain HTTP, so nothing else here notices when the SDK can't
 * check certificates, and then nobody can sign in. Needs the internet; signs in nowhere.
 */
@RunWith(AndroidJUnit4::class)
class HttpsTest {
    @Test
    fun theSdkReachesAPublicServer() = runBlocking {
        val failures = mutableListOf<String>()
        repeat(4) { attempt ->
            // Either will do, so that one server's bad day isn't ours.
            for (server in listOf("https://matrix-client.matrix.org", "https://mozilla.modular.im")) {
                try {
                    val signsIn = ClientBuilder().homeserverUrl(server).slidingSyncVersionBuilder(SlidingSyncVersionBuilder.NONE).build().use { client ->
                        client.homeserverLoginDetails().use { it.supportsOauthLogin() || it.supportsPasswordLogin() || it.supportsSsoLogin() }
                    }
                    if (signsIn) return@runBlocking
                    // The SDK keeps the reason to its log: "InvalidCertificate" there is ours, anything else the network's.
                    failures += "$server: no way to sign in, so it wasn't reached"
                } catch (failure: Exception) {
                    failures += "$server: ${failure.message}"
                }
            }
            delay(5_000L * (attempt + 1))
        }
        throw AssertionError("No server could be reached over HTTPS:\n${failures.joinToString("\n")}")
    }
}
