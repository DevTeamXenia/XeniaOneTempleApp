package com.xeniaone.templeapp.network

import com.xeniaone.templeapp.network.model.OrderKioskRequest
import com.xeniaone.templeapp.network.model.OrderKioskSummaryResponse
import com.xeniaone.templeapp.network.model.PaymentProviderResponse
import com.xeniaone.templeapp.network.model.SibCheckPaymentResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Url

interface OrderApiService {

    @GET("api/PaymentProvider/company/{companyId}")
    suspend fun getPaymentProviders(
        @Path("companyId") companyId: Int
    ): Response<PaymentProviderResponse>

    @POST("api/Order/kiosk/summary")
    suspend fun createKioskOrder(
        @Query("companyId") companyId: Int,
        @Query("branchId") branchId: Int,
        @Query("customerId") customerId: Int = 0,
        @Query("userId") userId: Int? = null,
        @Body request: OrderKioskRequest
    ): Response<OrderKioskSummaryResponse>

    @GET
    suspend fun checkSibPaymentStatus(
        @Url fullUrl: String
    ): Response<SibCheckPaymentResponse>


    @POST("api/Order/kiosk/placeOrder/{orderId}/Proccess")
    suspend fun processOrder(
        @Path("orderId") orderId: Int,
        @Query("companyId") companyId: Int,
        @Query("customerId") customerId: Int = 0,
        @Query("settled") settled: Boolean,
        @Query("iswhatsapp") isWhatsApp: Boolean,
        @Query("paymentRef") paymentRef: String? = null
    ): Response<OrderKioskSummaryResponse>
//
//    @GET("api/Order/status/checkPayment/{orderId}")
   @GET("/api/Order/razorpay/qr/checkPayment/{orderId}")
    suspend fun checkRazorpayPaymentStatus(
        @Path("orderId") orderId: Int,
        @Query("qrId") razorpayOrderId: String
    ): Response<SibCheckPaymentResponse>



    @GET("api/Order/{orderId}")
    suspend fun getOrderDetails(
        @Path("orderId") orderId: Long
    ): Response<com.xeniaone.templeapp.network.model.OrderDetailsResponse>

    @POST("api/Order/kiosk/placeOrder/{orderId}/Cancel")
    suspend fun cancelOrder(
        @Path("orderId") orderId: Int,
        @Query("companyId") companyId: Int,
        @Query("settled") settled: Boolean = false
    ): Response<OrderKioskSummaryResponse>

    @GET("api/Report/saleReport")
    suspend fun getSaleReport(
        @Query("pageIndex") pageIndex: Int = 1,
        @Query("pageSize") pageSize: Int = 1375,
        @Query("startDate") startDate: String,
        @Query("endDate") endDate: String
    ): Response<com.google.gson.JsonObject>

    @GET("api/Order/list")
    suspend fun getOrderList(
        @Query("companyId") companyId: Int,
        @Query("branchId") branchId: Int = 0,
        @Query("filter") filter: String = "all",
        @Query("startDate") startDate: String,
        @Query("endDate") endDate: String,
        @Query("pageIndex") pageIndex: Int = 1,
        @Query("pageSize") pageSize: Int = 20
    ): Response<com.google.gson.JsonObject>
}
