package com.example.chonline.notification

import android.util.Log
import com.example.chonline.network.ApiConfig
import okhttp3.*
import org.json.JSONObject
import java.io.IOException

/**
 * Сервис для работы с уведомлениями
 */
object NotificationService {
    private const val TAG = "NotificationService"
    
    /**
     * Отправить FCM токен на сервер для привязки к пользователю
     */
    fun sendFcmToken(email: String, token: String, callback: (Result<Unit>) -> Unit) {
        try {
            val client = OkHttpClient()
            
            val jsonBody = JSONObject().apply {
                put("email", email)
                put("fcmToken", token)
            }
            
            val requestBody = RequestBody.create(
                MediaType.parse("application/json"),
                jsonBody.toString()
            )
            
            val request = Request.Builder()
                .url("${ApiConfig.getBaseUrl()}/api/notifications/register-token")
                .post(requestBody)
                .build()
            
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    Log.e(TAG, "Ошибка отправки FCM токена: ${e.message}")
                    callback(Result.failure(e))
                }
                
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (response.isSuccessful) {
                            callback(Result.success(Unit))
                        } else {
                            callback(Result.failure(IOException("HTTP ${response.code}")))
                        }
                    }
                }
            })
        } catch (e: Exception) {
            callback(Result.failure(e))
        }
    }
    
    /**
     * Получить непрочитанные уведомления
     */
    fun getUnreadNotifications(email: String, callback: (Result<List<JSONObject>>) -> Unit) {
        val client = OkHttpClient()
        val url = "${ApiConfig.getBaseUrl()}/api/notifications/unread?email=$email"
        
        val request = Request.Builder()
            .url(url)
            .get()
            .build()
        
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                callback(Result.failure(e))
            }
            
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        val responseBody = response.body?.string() ?: "{}"
                        val jsonResponse = JSONObject(responseBody)
                        
                        if (response.isSuccessful && jsonResponse.optBoolean("success", false)) {
                            val notificationsArray = jsonResponse.optJSONArray("notifications") ?: org.json.JSONArray()
                            val notificationsList = mutableListOf<JSONObject>()
                            
                            for (i in 0 until notificationsArray.length()) {
                                notificationsArray.optJSONObject(i)?.let { notificationsList.add(it) }
                            }
                            
                            callback(Result.success(notificationsList))
                        } else {
                            callback(Result.failure(IOException("Ошибка получения уведомлений")))
                        }
                    } catch (e: Exception) {
                        callback(Result.failure(e))
                    }
                }
            }
        })
    }
    
    /**
     * Отметить уведомление как прочитанное
     */
    fun markNotificationAsRead(notificationId: String, email: String, callback: (Result<Unit>) -> Unit) {
        try {
            val client = OkHttpClient()
            
            val jsonBody = JSONObject().apply {
                put("email", email)
                put("notificationId", notificationId)
            }
            
            val requestBody = RequestBody.create(
                MediaType.parse("application/json"),
                jsonBody.toString()
            )
            
            val request = Request.Builder()
                .url("${ApiConfig.getBaseUrl()}/api/notifications/mark-read")
                .post(requestBody)
                .build()
            
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    callback(Result.failure(e))
                }
                
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (response.isSuccessful) {
                            callback(Result.success(Unit))
                        } else {
                            callback(Result.failure(IOException("HTTP ${response.code}")))
                        }
                    }
                }
            })
        } catch (e: Exception) {
            callback(Result.failure(e))
        }
    }
}
