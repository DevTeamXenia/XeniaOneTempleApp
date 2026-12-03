package com.xeniaone.templeapp.network.socket

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.xeniaone.templeapp.network.model.ProductResponse
import com.xeniaone.templeapp.network.model.SocketProduct
import com.google.gson.Gson
import com.microsoft.signalr.HubConnection
import com.microsoft.signalr.HubConnectionBuilder
import com.microsoft.signalr.HubConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    }

    private var hubConnection: HubConnection? = null
    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val mainHandler = Handler(Looper.getMainLooper())

    private var companyId: Int = 11
    private var branchId: Int = 3
    private var tableId: Int? = null
    private var retryCount = 0
    private var isReconnecting = false

    private val _connectionState = MutableStateFlow(HubConnectionState.DISCONNECTED)
    val connectionState: StateFlow<HubConnectionState> = _connectionState.asStateFlow()

    private val _productsFlow = MutableStateFlow<List<SocketProduct>>(emptyList())
    val productsFlow: StateFlow<List<SocketProduct>> = _productsFlow.asStateFlow()

    private val _ordersFlow = MutableStateFlow<String>("")
    val ordersFlow: StateFlow<String> = _ordersFlow.asStateFlow()

    private var currentStartTime = ""
    private var currentEndTime = ""
    private var currentPageIndex = 1
    private var currentTotalPages = 1
    private val accumulatedDeliveredOrders = mutableListOf<com.google.gson.JsonObject>()
    private val accumulatedAcceptedOrders = mutableListOf<com.google.gson.JsonObject>()

    fun requestOrders(startTime: String, endTime: String, page: Int = 1) {
        if (page == 1) {
            _ordersFlow.value = ""
            currentStartTime = startTime
            currentEndTime = endTime
            currentPageIndex = 1
            currentTotalPages = 1
            accumulatedDeliveredOrders.clear()
            accumulatedAcceptedOrders.clear()
        }
        Log.i(TAG, "📊 [SignalR Request Orders Page $page] startTime=$startTime, endTime=$endTime, state=${hubConnection?.connectionState}")
        val success = safeSend(
            "SendCatalogueUpdate",
            "Orders",
            companyId,
            branchId,
            null,
            null,
            page,
            50, // pageSize = 50
            "custom",
            startTime,
            endTime,
            null,
            null
        )
        if (!success && page == 1) {
            Log.w(TAG, "⚠️ [SignalR Request Orders] safeSend failed. Current state: ${hubConnection?.connectionState}. Triggering connect...")
            if (hubConnection == null || hubConnection?.connectionState == HubConnectionState.DISCONNECTED) {
                connect(companyId, branchId, tableId)
            } else {
                reconnect()
            }
        }
    }

    fun connect(companyId: Int, branchId: Int, tableId: Int? = null) {
        this.companyId = companyId
        this.branchId = branchId
        this.tableId = tableId

        if (hubConnection != null && hubConnection?.connectionState == HubConnectionState.CONNECTED) {
            requestProducts()
            return
        }

        try {
            hubConnection = HubConnectionBuilder
                .create(hubUrl)
                .build()

            hubConnection?.on(
                "ReceiveCatalogueUpdate",
                { type: String, payload: Any? ->
                    handleCatalogueUpdate(type, payload)
                },
                String::class.java,
                Any::class.java
            )

            hubConnection?.onClosed { error ->
                _connectionState.value = HubConnectionState.DISCONNECTED
                reconnect()
            }

            startConnection()
        } catch (e: Exception) {
        }
    }

    private fun startConnection() {
        hubConnection?.start()?.subscribe(
            {
                _connectionState.value = HubConnectionState.CONNECTED
                retryCount = 0
                isReconnecting = false

                // Join the company group
                safeSend("JoinCompanyGroup", companyId)

                // Directly request products
                requestProducts()
            },
            { error ->
                _connectionState.value = HubConnectionState.DISCONNECTED
                reconnect()
            }
        )
    }

    fun requestProducts(tableId: Int? = this.tableId) {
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

    private fun safeSend(method: String, vararg args: Any?): Boolean {
        return try {
            val conn = hubConnection ?: run {
                return false
            }
            if (conn.connectionState != HubConnectionState.CONNECTED) {
                if (!isReconnecting) reconnect()
                return false
            }
            val argsJson = gson.toJson(args)
            logLongJson(TAG, "📤 [SignalR Outbound Request] method='$method', args=$argsJson")
            conn.send(method, *args)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun handleCatalogueUpdate(type: String, payload: Any?) {
        if (payload == null) {
            return
        }
        try {
            val json = gson.toJson(payload)
            logLongJson(TAG, "📥 [SignalR Full Response] type=$type, size=${json.length}\n$json")

            if (type.equals("PRODUCT", ignoreCase = true)) {
                val response = gson.fromJson(json, ProductResponse::class.java)
                val list = response.products?.products ?: emptyList()
                _productsFlow.value = list
            } else if (type.contains("Order", ignoreCase = true) || type.contains("Item", ignoreCase = true) || type.contains("Sale", ignoreCase = true)) {
                try {
                    val parser = com.google.gson.JsonParser.parseString(json)
                    val jsonObj = if (parser.isJsonObject) parser.asJsonObject else null
                    val rootOrders = jsonObj?.getAsJsonObject("orders") ?: jsonObj?.getAsJsonObject("Orders")

                    val deliveredObj = rootOrders?.getAsJsonObject("DELIVERED") ?: rootOrders?.getAsJsonObject("Delivered")
                    val deliveredArr = deliveredObj?.getAsJsonArray("orders") ?: deliveredObj?.getAsJsonArray("Orders")
                    val deliveredTotalPages = deliveredObj?.get("totalPages")?.asInt ?: 1

                    val acceptedObj = rootOrders?.getAsJsonObject("ACCEPTED") ?: rootOrders?.getAsJsonObject("Accepted")
                    val acceptedArr = acceptedObj?.getAsJsonArray("orders") ?: acceptedObj?.getAsJsonArray("Orders")
                    val acceptedTotalPages = acceptedObj?.get("totalPages")?.asInt ?: 1

                    currentTotalPages = maxOf(deliveredTotalPages, acceptedTotalPages, 1)

                    deliveredArr?.forEach {
                        if (it.isJsonObject) accumulatedDeliveredOrders.add(it.asJsonObject)
                    }
                    acceptedArr?.forEach {
                        if (it.isJsonObject) accumulatedAcceptedOrders.add(it.asJsonObject)
                    }

                    Log.i(TAG, "📄 [Pagination Page $currentPageIndex/$currentTotalPages] Accumulated delivered=${accumulatedDeliveredOrders.size}, accepted=${accumulatedAcceptedOrders.size}")

                    if (currentPageIndex < currentTotalPages && currentPageIndex < 10) {
                        currentPageIndex++
                        requestOrders(currentStartTime, currentEndTime, currentPageIndex)
                    } else {
                        val finalJsonObj = com.google.gson.JsonObject().apply {
                            val ordersObj = com.google.gson.JsonObject().apply {
                                val dObj = com.google.gson.JsonObject().apply {
                                    val arr = com.google.gson.JsonArray()
                                    accumulatedDeliveredOrders.forEach { arr.add(it) }
                                    add("orders", arr)
                                }
                                val aObj = com.google.gson.JsonObject().apply {
                                    val arr = com.google.gson.JsonArray()
                                    accumulatedAcceptedOrders.forEach { arr.add(it) }
                                    add("orders", arr)
                                }
                                add("DELIVERED", dObj)
                                add("ACCEPTED", aObj)
                            }
                            add("orders", ordersObj)
                        }
                        _ordersFlow.value = gson.toJson(finalJsonObj)
                        Log.i(TAG, "✅ [All Pages Accumulated] Total emitted size=${_ordersFlow.value.length}")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "❌ [Pagination Error] ${e.message}")
                    _ordersFlow.value = json
                }
            }
        } catch (e: Exception) {
        }
    }

    private fun logLongJson(tag: String, message: String) {
        val maxLogSize = 3000
        if (message.length > maxLogSize) {
            var i = 0
            while (i < message.length) {
                val end = (i + maxLogSize).coerceAtMost(message.length)
                Log.d(tag, message.substring(i, end))
                i += maxLogSize
            }
        } else {
            Log.d(tag, message)
        }
    }

    private fun reconnect() {
        if (isReconnecting) return
        isReconnecting = true

        scope.launch {
            try {
                retryCount++
                val delayTime = (1000L * 2.0.pow(retryCount.toDouble()))
                    .toLong()
                    .coerceAtMost(10000L)
                delay(delayTime)

                if (hubConnection?.connectionState == HubConnectionState.CONNECTED) {
                    isReconnecting = false
                    return@launch
                }
                startConnection()
            } catch (e: Exception) {
            } finally {
                isReconnecting = false
            }
        }
    }

    fun disconnect() {
        try {
            hubConnection?.stop()
            _connectionState.value = HubConnectionState.DISCONNECTED
        } catch (e: Exception) {
        }
    }
}
