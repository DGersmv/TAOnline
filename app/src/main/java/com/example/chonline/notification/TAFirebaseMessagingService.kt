package com.example.chonline.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.chonline.LoginActivity
import com.example.chonline.R
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Сервис для обработки push-уведомлений от Firebase Cloud Messaging
 */
class TAFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "TAFCMService"
        private const val CHANNEL_ID = "taonline_notifications"
        private const val CHANNEL_NAME = "TAOnline Notifications"
        private const val CHANNEL_DESCRIPTION = "Уведомления о новых комментариях, сообщениях и документах"
        
        // Типы уведомлений
        const val TYPE_PHOTO_COMMENT = "PHOTO_COMMENT"
        const val TYPE_PANORAMA_COMMENT = "PANORAMA_COMMENT"
        const val TYPE_MESSAGE = "MESSAGE"
        const val TYPE_DOCUMENT = "DOCUMENT"
        const val TYPE_PROJECT = "PROJECT"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    /**
     * Вызывается при получении нового токена FCM
     */
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "Новый FCM токен: $token")
        
        // Сохраняем токен локально
        val prefs = getSharedPreferences("FCM_PREFS", Context.MODE_PRIVATE)
        prefs.edit().putString("fcm_token", token).apply()
        
        // Отправляем токен на сервер (если пользователь авторизован)
        sendTokenToServer(token)
    }

    /**
     * Вызывается при получении уведомления
     */
    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        Log.d(TAG, "Получено уведомление от: ${remoteMessage.from}")
        
        // Получаем данные из уведомления
        val data = remoteMessage.data
        val notificationType = data["type"] ?: ""
        val title = data["title"] ?: "Новое уведомление"
        val message = data["message"] ?: ""
        val objectId = data["objectId"] ?: ""
        val photoId = data["photoId"] ?: ""
        
        Log.d(TAG, "Тип уведомления: $notificationType, Заголовок: $title")
        
        // Показываем уведомление
        showNotification(title, message, notificationType, objectId, photoId)
    }

    /**
     * Создаем канал уведомлений (для Android 8.0+)
     */
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, importance).apply {
                description = CHANNEL_DESCRIPTION
                enableLights(true)
                enableVibration(true)
                setShowBadge(true)
            }
            
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    /**
     * Показываем уведомление
     */
    private fun showNotification(
        title: String,
        message: String,
        type: String,
        objectId: String,
        photoId: String
    ) {
        // Создаем Intent для открытия приложения при нажатии
        val intent = Intent(this, LoginActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("NOTIFICATION_TYPE", type)
            putExtra("OBJECT_ID", objectId)
            putExtra("PHOTO_ID", photoId)
        }
        
        val pendingIntentFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_ONE_SHOT
        }
        
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent, pendingIntentFlags
        )
        
        // Строим уведомление
        val notificationBuilder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        
        // Показываем уведомление
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notificationId = System.currentTimeMillis().toInt()
        notificationManager.notify(notificationId, notificationBuilder.build())
    }

    /**
     * Отправляем FCM токен на сервер для привязки к пользователю
     */
    private fun sendTokenToServer(token: String) {
        // Получаем email пользователя если он авторизован
        val userPrefs = getSharedPreferences("UserPrefs", Context.MODE_PRIVATE)
        val userEmail = userPrefs.getString("user_email", null)
        
        if (userEmail != null) {
            // Отправляем токен на сервер
            NotificationService.sendFcmToken(userEmail, token) { result ->
                if (result.isSuccess) {
                    Log.d(TAG, "FCM токен успешно отправлен на сервер")
                } else {
                    Log.e(TAG, "Ошибка отправки FCM токена: ${result.exceptionOrNull()?.message}")
                }
            }
        }
    }
}
