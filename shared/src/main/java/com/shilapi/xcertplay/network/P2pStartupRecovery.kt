package com.shilapi.xcertplay.network

import android.net.wifi.p2p.WifiP2pManager
import java.io.IOException

internal enum class P2pCreationMode { ALIGNED_5_GHZ, ALIGNED_2_GHZ, FIXED_5_GHZ, FIXED_2_GHZ, SYSTEM_DEFAULT }

internal data class P2pCreationRequest(val mode: P2pCreationMode, val frequencyMHz: Int? = null)

internal class P2pCreateRejected(val reason: Int, message: String) : IOException(message)

/** Only an explicit rejection permits another request; a timeout may still create a group. */
internal object P2pStartupRecovery {
    fun rememberedFrequency(frequency: Int): P2pCreationRequest? = when {
        frequency in 2412..2462 && (frequency - 2412) % 5 == 0 ->
            P2pCreationRequest(P2pCreationMode.FIXED_2_GHZ, frequency)
        frequency in listOf(5180, 5200, 5220, 5240, 5745, 5765, 5785, 5805, 5825) ->
            P2pCreationRequest(P2pCreationMode.FIXED_5_GHZ, frequency)
        else -> null
    }

    /** A band-only request still needs channel selection, which some BYD drivers cannot do. */
    fun plan(stationFrequency: Int?, preferred: P2pCreationRequest? = null): List<P2pCreationRequest> = buildList {
        val aligned24 = stationFrequency != null && stationFrequency in 2412..2462 &&
            (stationFrequency - 2412) % 5 == 0
        val aligned5 = stationFrequency in listOf(5180, 5200, 5220, 5240, 5745, 5765, 5785, 5805, 5825)
        val frequencies = mutableSetOf<Int>()
        fun channel(mode: P2pCreationMode, frequency: Int) {
            if (frequencies.add(frequency)) add(P2pCreationRequest(mode, frequency))
        }
        // A station on 5 GHz shares the radio with the group: another 5 GHz channel makes the radio
        // switch between the two, stalling video and starving music. A 2.4 GHz group runs alongside
        // without switching.
        val stationOnFiveGhz = stationFrequency != null && stationFrequency in 5150..5895
        val remembered = preferred?.frequencyMHz?.let(::rememberedFrequency)
        val rememberedSwitches = stationOnFiveGhz && remembered != null &&
            remembered.frequencyMHz!! in 5150..5895 && remembered.frequencyMHz != stationFrequency
        // The default API does not pin a channel. A cached success cannot prove it will avoid
        // hopping beside the current 5 GHz station, so keep it behind explicit channels there.
        if (preferred?.mode == P2pCreationMode.SYSTEM_DEFAULT && preferred.frequencyMHz == null &&
            !stationOnFiveGhz) add(preferred)
        else if (remembered != null && !rememberedSwitches) channel(remembered.mode, remembered.frequencyMHz!!)
        if (aligned24) channel(P2pCreationMode.ALIGNED_2_GHZ, requireNotNull(stationFrequency))
        if (aligned5) channel(P2pCreationMode.ALIGNED_5_GHZ, requireNotNull(stationFrequency))
        fun twoGhz() = listOf(2437, 2412, 2462).forEach { channel(P2pCreationMode.FIXED_2_GHZ, it) }
        fun fiveGhz() = listOf(5180, 5745).forEach { channel(P2pCreationMode.FIXED_5_GHZ, it) }
        // Keep a shared radio on its existing station channel when possible. Otherwise prefer
        // explicit non-DFS 5 GHz, then channels 6/1/11, except next to a 5 GHz station, where
        // 2.4 GHz comes first to avoid 5 GHz channel hopping.
        if (aligned24 || stationOnFiveGhz) { twoGhz(); fiveGhz() } else { fiveGhz(); twoGhz() }
        if (rememberedSwitches) channel(remembered.mode, remembered.frequencyMHz)
        // Some vendors only implement the default-configuration API. Use it last, after every
        // explicit-frequency option has been rejected, never before the 2.4 GHz attempts.
        if (none { it.mode == P2pCreationMode.SYSTEM_DEFAULT }) add(P2pCreationRequest(P2pCreationMode.SYSTEM_DEFAULT))
    }

    fun create(
        stationFrequency: Int?,
        beforeRetry: () -> Unit,
        preferred: P2pCreationRequest? = null,
        request: (P2pCreationRequest) -> Unit,
    ): P2pCreationRequest {
        val modes = plan(stationFrequency, preferred)
        var retriedBusy = false
        for ((index, mode) in modes.withIndex()) {
            while (true) {
                try {
                    request(mode)
                    return mode
                } catch (failure: P2pCreateRejected) {
                    when {
                        failure.reason == WifiP2pManager.BUSY && !retriedBusy -> {
                            retriedBusy = true
                            beforeRetry()
                        }
                        failure.reason == WifiP2pManager.ERROR && index < modes.lastIndex -> {
                            beforeRetry()
                            break
                        }
                        else -> throw failure
                    }
                }
            }
        }
        error("No Wi-Fi Direct creation mode attempted")
    }
}
