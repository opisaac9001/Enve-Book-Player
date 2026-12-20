package com.enve.app.playback.upnp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody

class SpeakerClient(context: Context) {
    private val connectivity =
        checkNotNull(context.applicationContext.getSystemService(ConnectivityManager::class.java))

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("Connection", "close").build())
            }
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(IO_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(IO_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun discover(): List<Speaker> = withContext(Dispatchers.IO) {
        val network = lanNetwork() ?: return@withContext emptyList()
        val client = client(network)
        val locations = search(network)
        val devices = coroutineScope {
            locations.map { async { describe(client, it) } }.awaitAll()
        }.filterNotNull().distinctBy { it.udn }
        val (sonos, renderers) = devices.partition { it.sonos }
        val speakers = sonosSpeakers(client, sonos) + renderers.mapNotNull { it.speaker() }
        speakers.distinctBy { it.id }
            .map { it.copy(networkHandle = network.networkHandle) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    suspend fun load(
        speaker: Speaker,
        url: String,
        mime: String,
        title: String,
        author: String,
        artworkUrl: String?,
        durationMs: Long,
    ) {
        if (url.toHttpUrlOrNull() == null) throw UpnpException("Stream URL must be HTTP")
        if (!Didl.isMimeType(mime)) throw UpnpException("Invalid MIME type")
        val metadata = Didl.metadata(url, mime, title, author, artworkUrl, durationMs)
        transport(speaker, "SetAVTransportURI", "CurrentURI" to url, "CurrentURIMetaData" to metadata)
    }

    suspend fun play(speaker: Speaker) {
        transport(speaker, "Play", "Speed" to "1")
    }

    suspend fun pause(speaker: Speaker) {
        transport(speaker, "Pause")
    }

    suspend fun stop(speaker: Speaker) {
        transport(speaker, "Stop")
    }

    suspend fun seek(speaker: Speaker, positionMs: Long) {
        transport(speaker, "Seek", "Unit" to "REL_TIME", "Target" to formatUpnpTime(positionMs))
    }

    suspend fun status(speaker: Speaker): SpeakerStatus {
        val transportInfo = transport(speaker, "GetTransportInfo")
        val positionInfo = transport(speaker, "GetPositionInfo")
        val state = transportInfo["CurrentTransportState"]?.trim()?.uppercase(Locale.ROOT)
            ?: throw UpnpException("Transport state unavailable")
        return SpeakerStatus(
            state = state,
            uri = positionInfo["TrackURI"]?.trim()?.takeIf { it.isNotEmpty() },
            positionMs = parseUpnpTime(positionInfo["RelTime"]),
            durationMs = parseUpnpTime(positionInfo["TrackDuration"])?.takeIf { it > 0 },
        )
    }

    suspend fun volume(speaker: Speaker): Int {
        val result = if (usesGroupVolume(speaker)) {
            control(speaker, speaker.groupRenderingControlUrl, speaker.groupRenderingControlType, "GetGroupVolume", INSTANCE)
        } else {
            control(speaker, speaker.renderingControlUrl, speaker.renderingControlType, "GetVolume", INSTANCE, MASTER)
        }
        return result["CurrentVolume"]?.trim()?.toIntOrNull()?.coerceIn(0, MAX_VOLUME)
            ?: throw UpnpException("Volume unavailable")
    }

    suspend fun setVolume(speaker: Speaker, volume: Int) {
        val desired = "DesiredVolume" to volume.coerceIn(0, MAX_VOLUME).toString()
        if (usesGroupVolume(speaker)) {
            val url = speaker.groupRenderingControlUrl
            val type = speaker.groupRenderingControlType
            control(speaker, url, type, "SnapshotGroupVolume", INSTANCE)
            control(speaker, url, type, "SetGroupVolume", INSTANCE, desired)
        } else {
            control(speaker, speaker.renderingControlUrl, speaker.renderingControlType, "SetVolume", INSTANCE, MASTER, desired)
        }
    }

    private fun usesGroupVolume(speaker: Speaker) = speaker.sonos && speaker.groupRenderingControlUrl != null

    private suspend fun transport(speaker: Speaker, action: String, vararg arguments: Pair<String, String>) =
        control(speaker, speaker.avTransportUrl, speaker.avTransportType, action, INSTANCE, *arguments)

    private suspend fun control(
        speaker: Speaker,
        controlUrl: String?,
        serviceType: String,
        action: String,
        vararg arguments: Pair<String, String>,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val url = controlUrl?.let { lanHttpUrl(it, speaker.host) }
            ?: throw UpnpException("${speaker.name} does not support $action")
        val network = lanNetwork() ?: throw UpnpException("Not connected to a local network")
        if (network.networkHandle != speaker.networkHandle) throw UpnpException("Network changed")
        soap(client(network), url, serviceType, action, arguments.toList())
    }

    private suspend fun soap(
        client: OkHttpClient,
        url: HttpUrl,
        serviceType: String,
        action: String,
        arguments: List<Pair<String, String>>,
    ): Map<String, String> {
        val request = Request.Builder()
            .url(url)
            .header("SOAPACTION", "\"$serviceType#$action\"")
            .post(Soap.envelope(serviceType, action, arguments).toRequestBody(XML))
            .build()
        val response = client.fetch(request, MAX_SOAP_BYTES)
        if (response.code !in 200..299) {
            throw Soap.fault(response.body, action) ?: UpnpException("$action failed with HTTP ${response.code}")
        }
        return Soap.response(response.body, action)
    }

    private fun lanNetwork(): Network? {
        val network = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        val local = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return network.takeIf { local && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
    }

    private fun client(network: Network): OkHttpClient =
        baseClient.newBuilder().socketFactory(network.socketFactory).build()

    private suspend fun search(network: Network): Set<HttpUrl> {
        val localAddress = connectivity.getLinkProperties(network)?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && isLanIpv4(it.hostAddress.orEmpty()) }
            ?: return emptySet()
        val found = LinkedHashSet<HttpUrl>()
        DatagramSocket(InetSocketAddress(localAddress, 0)).use { socket ->
            network.bindSocket(socket)
            socket.soTimeout = RECEIVE_SLICE_MS
            val target = InetSocketAddress(InetAddress.getByName(Ssdp.ADDRESS), Ssdp.PORT)
            val request = DatagramPacket(Ssdp.searchRequest, Ssdp.searchRequest.size, target)
            val buffer = ByteArray(Ssdp.MAX_PACKET_BYTES)
            val deadline = SystemClock.elapsedRealtime() + DISCOVERY_WINDOW_MS
            var nextSearchAt = 0L
            var searches = 0
            while (found.size < MAX_DEVICES) {
                currentCoroutineContext().ensureActive()
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline) break
                if (searches < SEARCH_REPEATS && now >= nextSearchAt) {
                    socket.send(request)
                    searches++
                    nextSearchAt = now + SEARCH_INTERVAL_MS
                }
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val source = (packet.address as? Inet4Address)?.hostAddress ?: continue
                Ssdp.location(String(packet.data, 0, packet.length, Charsets.UTF_8), source)?.let(found::add)
            }
        }
        return found
    }

    private suspend fun describe(client: OkHttpClient, location: HttpUrl): DeviceDescription? = try {
        val request = Request.Builder().url(location).header("Accept", "text/xml, application/xml").build()
        val response = client.fetch(request, MAX_DESCRIPTION_BYTES)
        if (response.code == 200) DeviceDescription.parse(response.body, location) else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun sonosSpeakers(client: OkHttpClient, devices: List<DeviceDescription>): List<Speaker> {
        val byUuid = devices.associateBy { it.udn }
        for (device in devices.take(TOPOLOGY_ATTEMPTS)) {
            val endpoint = device.zoneGroupTopology ?: continue
            val groups = try {
                val result = soap(client, endpoint.controlUrl, endpoint.type, ZoneGroupTopology.SERVICE_ACTION, emptyList())
                ZoneGroupTopology.parse(result["ZoneGroupState"] ?: continue)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            return ZoneGroupTopology.speakers(groups, byUuid)
        }
        return emptyList()
    }

    private class Fetched(val code: Int, val body: String)

    private suspend fun OkHttpClient.fetch(request: Request, limit: Long): Fetched {
        val inFlight = newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { inFlight.cancel() }
            inFlight.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val fetched = try {
                        response.use { Fetched(it.code, it.body?.boundedText(limit).orEmpty()) }
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                        return
                    }
                    continuation.resume(fetched)
                }
            })
        }
    }

    private fun ResponseBody.boundedText(limit: Long): String {
        if (contentLength() > limit) throw UpnpException("Response too large")
        val source = source()
        if (source.request(limit + 1)) throw UpnpException("Response too large")
        return source.buffer.readString(contentType()?.charset() ?: Charsets.UTF_8)
    }

    private companion object {
        val XML = "text/xml; charset=utf-8".toMediaType()
        val INSTANCE = "InstanceID" to "0"
        val MASTER = "Channel" to "Master"
        const val MAX_VOLUME = 100
        const val CONNECT_TIMEOUT_MS = 2_000L
        const val IO_TIMEOUT_MS = 4_000L
        const val CALL_TIMEOUT_MS = 6_000L
        const val RECEIVE_SLICE_MS = 250
        const val DISCOVERY_WINDOW_MS = 3_000L
        const val SEARCH_INTERVAL_MS = 1_000L
        const val SEARCH_REPEATS = 3
        const val MAX_DEVICES = 48
        const val TOPOLOGY_ATTEMPTS = 3
        const val MAX_DESCRIPTION_BYTES = 256L * 1024
        const val MAX_SOAP_BYTES = 1024L * 1024
    }
}
