package dev.send.matrix.calls.backend;

import android.content.Context;
import io.element.android.call.api.ElementCallDispatchers;
import io.element.android.call.api.rtc.MatrixRtcClient;
import io.element.android.call.impl.rtc.RustMatrixRtcClient;
import kotlinx.coroutines.CoroutineScope;
import org.matrix.rtc.MatrixBackend;

/**
 * Element Call's own client, as `ElementCallStack.Builder` makes it when it is given none. The builder takes another
 * client but doesn't hand out its own to wrap, and the class is `internal` to Kotlin; Java can name it, checked by the
 * compiler.
 */
final class RtcClients {
    private RtcClients() {}

    static MatrixRtcClient rust(Context context, MatrixBackend backend, CoroutineScope scope) {
        return new RustMatrixRtcClient(backend, ElementCallDispatchers.Companion.getDefault(), context, scope);
    }
}
