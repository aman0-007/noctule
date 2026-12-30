package io.github.aman0007.noctule.audio.internal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.aman0007.noctule.audio.OutputDeviceType
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import java.util.concurrent.atomic.AtomicBoolean

internal class AndroidRouteSource(
    private val context: Context,
    private val audioManager: AudioManager,
) : RouteSource {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Android 13+ can say where media really goes. Before that we only know what is connected, so a
     * watch or car that is connected but not playing media also counts.
     */
    override fun mediaOutputs(): List<OutputDeviceType> {
        val devices = if (Build.VERSION.SDK_INT >= 33) {
            audioManager.getAudioDevicesForAttributes(burstAttributes)
        } else {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).asList()
        }
        return devices.map { OutputDeviceType.of(it.type) }
    }

    fun speaker(): AudioDeviceInfo? = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    override fun watchUntil(onChange: () -> Boolean): () -> Unit {
        val unregistered = AtomicBoolean(false)
        lateinit var callback: AudioDeviceCallback
        val unregister: () -> Unit = {
            if (unregistered.compareAndSet(false, true)) {
                audioManager.unregisterAudioDeviceCallback(callback)
            }
        }
        callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = changed()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = changed()
            private fun changed() {
                if (!unregistered.get() && onChange()) unregister()
            }
        }
        audioManager.registerAudioDeviceCallback(callback, mainHandler)
        // Re-check immediately in case the device changed between the caller's check and registration.
        if (onChange()) unregister()
        return unregister
    }

    /** Emits on collection and whenever outputs may have changed. */
    fun changes(): Flow<Unit> = callbackFlow {
        trySend(Unit)
        val devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) {
                trySend(Unit)
            }

            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) {
                trySend(Unit)
            }
        }
        // A system broadcast, so no exported flag is needed. It arrives before the device callback.
        val noisy = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        audioManager.registerAudioDeviceCallback(devices, mainHandler)
        try {
            context.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        } catch (t: Throwable) {
            audioManager.unregisterAudioDeviceCallback(devices)
            throw t
        }
        awaitClose {
            context.unregisterReceiver(noisy)
            audioManager.unregisterAudioDeviceCallback(devices)
        }
    }.conflate()
}
