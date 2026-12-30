package com.jojo.pebbleshutter

import android.os.SystemClock
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Receives presses from the watch (Shutter Remote watch app) through the Pebble app
 * and tells the watch whether the shutter was pressed.
 */
class ShutterListenerService : BasePebbleListenerService() {

    companion object {
        val WATCHAPP_UUID: UUID = UUID.fromString("4ef3430e-3ba5-442a-baef-b75bc300942c")

        // The same numbers are used in src/c/main.c on the watch
        private const val KEY_COMMAND = 1u
        private const val KEY_RESULT = 2u
        private const val KEY_REQUEST = 3u
        private const val KEY_FRAME = 4u
        private const val KEY_DISPLAY_COLOR = 5u
        private const val KEY_DISPLAY_WIDTH = 6u
        private const val KEY_DISPLAY_HEIGHT = 7u
        private const val KEY_SHOWN = 8u
        private const val CMD_SHOOT = 1
        private const val CMD_PREVIEW = 2
        private const val RES_SERVICE_OFF = 4
    }

    // A replacement request, shutter press or watch exit can invalidate a pending frame.
    private val frames = mutableMapOf<WatchIdentifier, Job>()

    // The last picture sent to each watch, with the request that it answered. The watch names the picture it
    // shows, so if one gets lost the next message contains everything again.
    private class Sent(val request: Int, val picture: ShownPicture)
    private val sent = mutableMapOf<WatchIdentifier, Sent>()
    private var stats = PreviewStats()
    private var idle: Job? = null

    private fun logStats() {
        stats.summary()?.let(ShutterService::log)
        stats = PreviewStats()
    }

    override suspend fun onMessageReceived(
        watchappUUID: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier,
    ): ReceiveResult {
        if (watchappUUID != WATCHAPP_UUID) return ReceiveResult.Nack

        fun number(key: UInt) = when (val item = data[key]) {
            is PebbleDictionaryItem.UInt32 -> item.value.toInt()
            is PebbleDictionaryItem.Int32 -> item.value
            is PebbleDictionaryItem.UInt8 -> item.value.toInt()
            is PebbleDictionaryItem.Int8 -> item.value.toInt()
            else -> null
        }
        when (number(KEY_COMMAND)) {
            CMD_PREVIEW -> {
                val token = number(KEY_REQUEST)?.takeIf { it in 0..255 } ?: return ReceiveResult.Nack
                fun size(key: UInt) = number(key)?.takeIf { it in 1..255 }
                val screen = WatchScreen(
                    size(KEY_DISPLAY_WIDTH) ?: return outdatedWatchApp(),
                    size(KEY_DISPLAY_HEIGHT) ?: return outdatedWatchApp(),
                    color = number(KEY_DISPLAY_COLOR) == 1)
                frames.remove(watch)?.cancel()
                stats.requested(SystemClock.elapsedRealtime())
                // The watch doesn't say when the preview is turned off.
                idle?.cancel()
                idle = coroutineScope.launch {
                    delay(6_000)
                    logStats()
                }
                val before = sent[watch]?.takeIf { it.request == number(KEY_SHOWN) }?.picture
                frames[watch] = coroutineScope.launch {
                    val answer = try {
                        previewFrame(applicationContext, token.toByte(), screen, before)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ShutterService.logPreview("failed with ${e.javaClass.simpleName}: ${e.message}")
                        PreviewReply(byteArrayOf(token.toByte(), 3))
                    }
                    if (answer.shown != null) sent[watch] = Sent(token, answer.shown)
                    val started = SystemClock.elapsedRealtime()
                    val delivered = reply(watch, mapOf(KEY_FRAME to PebbleDictionaryItem.Bytes(answer.message)))
                    stats.add(answer, started, if (delivered) SystemClock.elapsedRealtime() else null)
                    if (answer.failed) logStats() // such as after leaving the camera
                }
                return ReceiveResult.Ack
            }
            CMD_SHOOT -> frames.remove(watch)?.cancel()
            else -> return ReceiveResult.Ack
        }

        val service = ShutterService.instance
        val code = if (service == null) {
            ShutterService.log("Command from the watch, but the service is off")
            RES_SERVICE_OFF
        } else {
            ShutterService.log("Command from the watch: shoot")
            service.pressShutter(ShutterService.Mode.AUTO).code
        }

        // The reply is sent separately so the acknowledgement is not delayed
        coroutineScope.launch { reply(watch, mapOf(KEY_RESULT to PebbleDictionaryItem.UInt8(code))) }
        return ReceiveResult.Ack
    }

    private fun outdatedWatchApp(): ReceiveResult {
        ShutterService.logPreview("update the watch app, it did not send its screen size")
        return ReceiveResult.Nack
    }

    /** Returns true once the watch has confirmed the message. */
    private suspend fun reply(watch: WatchIdentifier, data: PebbleDictionary): Boolean {
        val sender = DefaultPebbleSender(applicationContext)
        try {
            val result = sender.sendDataToPebble(
                WATCHAPP_UUID,
                data,
                listOf(watch)
            )
            val problem = if (result == null) "the Pebble app is unavailable"
                else result[watch]?.takeIf { it != TransmissionResult.Success }?.toString()
            if (problem != null) {
                if (result?.get(watch) == TransmissionResult.FailedDifferentAppOpen) ShutterService.logPreview("the watch app was closed")
                else if (KEY_FRAME in data) ShutterService.logPreview("a frame did not reach the watch: $problem")
                else ShutterService.log("Could not reply to the watch: $problem")
            }
            return problem == null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ShutterService.log("Error replying to the watch: ${e.message}")
            return false
        } finally {
            sender.close()
        }
    }

    override fun onAppOpened(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID != WATCHAPP_UUID) return
        ShutterService.log("Shutter Remote opened on the watch")
        coroutineScope.launch(Dispatchers.Default) { WatchColors.prepare() }
    }

    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID == WATCHAPP_UUID) {
            frames.remove(watch)?.cancel()
            sent.remove(watch)
            idle?.cancel()
            logStats()
            ShutterService.logPreview(null)
            ShutterService.log("Shutter Remote closed on the watch")
        }
    }
}
