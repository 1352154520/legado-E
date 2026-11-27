package io.legado.app.lib.cronet

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

internal object MynosCronetFallback {
    fun finish(chain: Interceptor.Chain, original: Request, cronet: Response): Response {
        if (cronet.code != 403 || chain.call().isCanceled()) return cronet

        val host = original.url.host
        val path = original.url.encodedPath
        val readRequest = when {
            host == "api.hotedge.org" && original.method == "GET" ->
                path.startsWith("/api/comic/") || path.startsWith("/api/library/")
            host == "api.hotedge.org" && original.method == "POST" ->
                path == "/api/search/keywords"
            host == "cdn.nnrsh.cn" && original.method == "GET" -> true
            else -> false
        }
        val body = original.body
        if (!readRequest || body?.isOneShot() == true || body?.isDuplex() == true) return cronet

        cronet.close()
        // Continue past Cronet with the original headers and body.
        return chain.proceed(original)
    }
}
