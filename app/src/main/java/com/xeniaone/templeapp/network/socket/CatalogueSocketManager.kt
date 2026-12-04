package com.xeniaone.templeapp.network.socket

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.microsoft.signalr.HubConnection
import com.microsoft.signalr.HubConnectionBuilder
import com.microsoft.signalr.HubConnectionState
import com.xeniaone.templeapp.BuildConfig
import com.xeniaone.templeapp.network.model.ProductResponse
import com.xeniaone.templeapp.network.model.SocketProduct
import io.reactivex.rxjava3.disposables.Disposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.pow

class CatalogueSocketManager(
    private val hubUrl: String = "https://oneapi.xeniapos.com/catalogueHub"
) {

    companion object {
        private const val TAG = "CatalogueSocketManager"
        private const val MAX_DEBUG_LOG_CHARS = 1500
    }

    private val connectionLock = Any()
    private var hubConnection: HubConnection? = null
    private var startDisposable: Disposable? = null
    private var reconnectJob: Job? = null

    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile private var companyId: Int = 11
    @Volatile private var branchId: Int = 3
    @Volatile private var tableId: Int? = null
    @Volatile private var retryCount = 0
    @Volatile private var isManuallyDisconnected = false
    @Volatile private var joinedCompanyId: Int? = null

    private val _connectionState = MutableStateFlow(HubConnectionState.DISCONNECTED)
    val connectionState: StateFlow<HubConnectionState> = _connectionState.asStateFlow()

    private val _productsFlow = MutableStateFlow<List<SocketProduct>>(emptyList())
    val productsFlow: StateFlow<List<SocketProduct>> = _productsFlow.asStateFlow()

    fun connect(companyId: Int, branchId: Int, tableId: Int? = null) {
        this.companyId = companyId
        this.branchId = branchId
        this.tableId = tableId
        this.isManuallyDisconnected = false

        scope.launch {
            ensureConnectedOnIo()
        }
    }

    private fun ensureConnectedOnIo() {
        synchronized(connectionLock) {
            if (isManuallyDisconnected) return

            if (hubConnection == null) {
                try {
                    val conn = HubConnectionBuilder
                        .create(hubUrl)
                        .build()

                    conn.on(
                        "ReceiveCatalogueUpdate",
                        { type: String, payload: JsonElement? ->
                            handleCatalogueUpdate(type, payload)
                        },
                        String::class.java,
                        JsonElement::class.java
                    )

                    conn.onClosed { error ->
                        _connectionState.value = HubConnectionState.DISCONNECTED
                        joinedCompanyId = null
                        if (!isManuallyDisconnected) {
                            Log.w(TAG, "SignalR closed: ${error?.message ?: "unknown"}")
                            scheduleReconnect()
                        }
                    }

                    hubConnection = conn
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to build HubConnection: ${t.message}", t)
                    _connectionState.value = HubConnectionState.DISCONNECTED
                    scheduleReconnect()
                    return
                }
            }

            val conn = hubConnection ?: return
            when (conn.connectionState) {
                HubConnectionState.CONNECTED -> {
                    _connectionState.value = HubConnectionState.CONNECTED
                    if (joinedCompanyId != companyId) {
                        if (safeSend("JoinCompanyGroup", companyId)) {
                            joinedCompanyId = companyId
                        }
                    }
                    requestProducts()
                }
                HubConnectionState.CONNECTING -> {
                    _connectionState.value = HubConnectionState.CONNECTING
                }
                HubConnectionState.DISCONNECTED -> {
                    reconnectJob?.cancel()
                    reconnectJob = null
                    startConnectionLocked(conn)
                }
            }
        }
    }

    private fun startConnectionLocked(conn: HubConnection) {
        if (isManuallyDisconnected) return
        if (conn.connectionState != HubConnectionState.DISCONNECTED) return

        startDisposable?.dispose()
        startDisposable = null
        _connectionState.value = HubConnectionState.CONNECTING

        try {
            startDisposable = conn.start().subscribe(
                {
                    _connectionState.value = HubConnectionState.CONNECTED
                    retryCount = 0

                    if (safeSend("JoinCompanyGroup", companyId)) {
                        joinedCompanyId = companyId
                    }
                    requestProducts()
                },
                { error ->
                    _connectionState.value = HubConnectionState.DISCONNECTED
                    joinedCompanyId = null
                    Log.w(TAG, "SignalR start error: ${error.message}")
                    if (!isManuallyDisconnected) {
                        scheduleReconnect()
                    }
                }
            )
        } catch (t: Throwable) {
            _connectionState.value = HubConnectionState.DISCONNECTED
            Log.e(TAG, "SignalR start threw: ${t.message}", t)
            if (!isManuallyDisconnected) {
                scheduleReconnect()
            }
        }
    }

    fun requestProducts(tableId: Int? = this.tableId) {
        scope.launch {
            safeSend(
                "SendCatalogueUpdate",
                "PRODUCT",
                companyId,
                branchId,
                null,
                null,
                1,
                36,
                "all",
                null,
                null,
                null,
                tableId
            )
        }
    }

    private fun safeSend(method: String, vararg args: Any?): Boolean {
        return try {
            val conn = hubConnection ?: return false
            if (conn.connectionState != HubConnectionState.CONNECTED) {
                return false
            }
            if (BuildConfig.DEBUG) {
                val argsJson = gson.toJson(args)
                Log.d(TAG, "📤 [SignalR Outbound] method='$method', args=${argsJson.take(MAX_DEBUG_LOG_CHARS)}")
            }
            conn.send(method, *args)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "SignalR send failed ($method): ${t.message}")
            false
        }
    }

    private fun handleCatalogueUpdate(type: String, payload: JsonElement?) {
        if (payload == null || payload.isJsonNull) {
            return
        }
        try {
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "📥 [SignalR Inbound] type=$type")
            }

            if (type.equals("PRODUCT", ignoreCase = true)) {
                val response = gson.fromJson(payload, ProductResponse::class.java)
                val list = response?.products?.products ?: emptyList()
                _productsFlow.value = list
            }
        } catch (t: Throwable) {
            Log.e(TAG, "❌ [SignalR Handle Error] type=$type: ${t.message}")
        }
    }

    private fun scheduleReconnect() {
        synchronized(connectionLock) {
            if (isManuallyDisconnected) return
            if (reconnectJob?.isActive == true) return

            reconnectJob = scope.launch {
                try {
                    val attempt = retryCount.coerceAtMost(10)
                    retryCount++
                    val delayTime = (1000L * 2.0.pow(attempt.toDouble()))
                        .toLong()
                        .coerceAtMost(15000L)
                    delay(delayTime)

                    if (isManuallyDisconnected) return@launch
                    ensureConnectedOnIo()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun disconnect() {
        isManuallyDisconnected = true
        joinedCompanyId = null
        synchronized(connectionLock) {
            reconnectJob?.cancel()
            reconnectJob = null
            startDisposable?.dispose()
            startDisposable = null
            val conn = hubConnection
            _connectionState.value = HubConnectionState.DISCONNECTED
            if (conn != null) {
                scope.launch {
                    try {
                        conn.stop().subscribe({}, {})
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }
}
