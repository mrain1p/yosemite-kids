package io.yosemitekids.app.data

import okhttp3.Request as OkRequest
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/** Bridges NewPipeExtractor's Downloader to OkHttp. */
class OkHttpDownloader : Downloader() {

    private val client = Http.client

    companion object {
        // A stable desktop UA keeps YouTube serving the markup the extractor expects.
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:127.0) Gecko/20100101 Firefox/127.0"
    }

    override fun execute(request: Request): Response {
        val bodyBytes = request.dataToSend()
        val builder = OkRequest.Builder()
            .url(request.url())
            .method(request.httpMethod(), bodyBytes?.toRequestBody())
            .addHeader("User-Agent", USER_AGENT)

        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }

        val asked = builder.build()
        val answered = try {
            client.newCall(asked).execute()
        } catch (e: Http.Refused) {
            // Only the hub refuses, and only a host its list does not name.
            // When that is not the host asked for, it is where YouTube's
            // answer sent the request - its captcha page on www.google.com,
            // when it wants one. That redirect used to be followed to a 429,
            // which is a bot wall here; refused, it has to stay one, or the
            // walk would carry on to the next channel and the retry would ask
            // twice, sooner, where a wall waits and asks once.
            if (e.host == asked.url.host) throw e
            throw ReCaptchaException(
                "YouTube sent the hub to ${e.host}, which is not on its allow-list", request.url()
            ).apply { initCause(e) }
        }
        answered.use { resp ->
            if (resp.code == 429) {
                throw ReCaptchaException("reCaptcha challenge requested", request.url())
            }
            return Response(
                resp.code,
                resp.message,
                resp.headers.toMultimap(),
                resp.body?.string(),
                resp.request.url.toString()
            )
        }
    }
}
