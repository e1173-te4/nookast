package ru.e1173.nookast.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import ru.e1173.nookast.core.errors.bestEffort

/** How long the internet has to be gone before the lists say so: a hop from Wi-Fi to mobile data takes less. */
internal const val OFFLINE_SETTLE_MS = 3_000L

/**
 * Whether the lists show «No internet» (BL-029): the default network has had no working internet for
 * [OFFLINE_SETTLE_MS], Wi-Fi without internet included. Its return shows at once.
 */
internal fun Context.offlineStatus(): Flow<Boolean> = offlineAfterSettling(internetValidated())

@OptIn(ExperimentalCoroutinesApi::class)
internal fun offlineAfterSettling(validated: Flow<Boolean>): Flow<Boolean> = validated
    .distinctUntilChanged()
    .transformLatest { online ->
        if (!online) delay(OFFLINE_SETTLE_MS)
        emit(!online)
    }
    .distinctUntilChanged()

/** VALIDATED of the default network, the same sign the player goes by (DEC-081). */
private fun Context.internetValidated(): Flow<Boolean> = callbackFlow {
    val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) {
        trySend(true)
        awaitClose()
        return@callbackFlow
    }
    fun NetworkCapabilities?.validated() = this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    // Without any network no callback comes after registration, so the first answer is read here.
    trySend(runCatching { connectivity.getNetworkCapabilities(connectivity.activeNetwork) }.getOrNull().validated())
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(capabilities.validated())
        }

        override fun onLost(network: Network) {
            trySend(false)
        }
    }
    val registered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
    awaitClose { if (registered) bestEffort { connectivity.unregisterNetworkCallback(callback) } }
}.conflate()
