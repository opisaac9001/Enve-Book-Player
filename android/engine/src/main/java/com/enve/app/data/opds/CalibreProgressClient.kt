package com.enve.app.data.opds

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Url
import javax.inject.Inject
import javax.inject.Singleton

interface CalibreProgressApi {

    @GET
    suspend fun lastReadPositions(
        @Url url: String,
        @Header("Accept") accept: String,
    ): Response<ResponseBody>

    @POST
    suspend fun setLastReadPosition(
        @Url url: String,
        @Body body: RequestBody,
    ): Response<ResponseBody>
}

sealed interface CalibreProgressResponse {
    data class Position(val position: CalibreReadPosition?) : CalibreProgressResponse

    data object Saved : CalibreProgressResponse

    data object Unauthorized : CalibreProgressResponse

    data class Failure(val status: Int) : CalibreProgressResponse
}

@Singleton
class CalibreProgressClient @Inject constructor(retrofit: Retrofit) {

    private val api: CalibreProgressApi by lazy { retrofit.create(CalibreProgressApi::class.java) }

    suspend fun fetch(reference: CalibreBookReference): CalibreProgressResponse {
        val response = api.lastReadPositions(reference.lastReadPositionsUrl(), JSON_MEDIA_TYPE)
        return when {
            response.isSuccessful -> CalibreProgressResponse.Position(
                parseCalibreReadPositions(response.body()?.use { it.string() }, reference),
            )
            else -> failure(response)
        }
    }

    suspend fun update(
        reference: CalibreBookReference,
        device: String,
        calibreCfi: String,
        positionFraction: Float,
    ): CalibreProgressResponse {
        val body = calibreSetPositionBody(device, calibreCfi, positionFraction).toRequestBody(jsonMediaType)
        val response = api.setLastReadPosition(reference.setLastReadPositionUrl(), body)
        if (!response.isSuccessful) return failure(response)
        response.body()?.close()
        return CalibreProgressResponse.Saved
    }

    private fun failure(response: Response<ResponseBody>): CalibreProgressResponse {
        response.errorBody()?.close()
        return when (response.code()) {
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> CalibreProgressResponse.Unauthorized
            else -> CalibreProgressResponse.Failure(response.code())
        }
    }

    private companion object {
        const val JSON_MEDIA_TYPE = "application/json"
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        val jsonMediaType = JSON_MEDIA_TYPE.toMediaType()
    }
}
