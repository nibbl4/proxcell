package com.nibbl4.proxcell.permission

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log

/**
 * Sistem ekranı açmanın **tek** güvenli yolu.
 *
 * Adım 1'de [BatteryExemption] içinde yazıldı, Adım 1b'de buraya çıkarıldı: ikinci bir
 * çağıran ([SystemScreens]) gelince aynı disiplinin kopyalanması gerekiyordu. Kural tek
 * cümle: **bu paketten çıplak `startActivity` çağrılmaz.**
 *
 * Niçin: buradan açılan Intent'lerin hepsi başarısız olabilir — OEM ekranı kaldırmış
 * olabilir, hedef başka bir cihazda hiç olmayabilir, çözülen bir hedef `exported=false`
 * yüzünden açılmayabilir. Yakalanmayan bir `ActivityNotFoundException` kullanıcının
 * "çözüm" düğmesine bastığında çökme demek olurdu — düzeltmeye çalıştığımız şeyin tam
 * tersi.
 */
internal fun Activity.launchSystemScreen(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (e: ActivityNotFoundException) {
    Log.w(TAG, "ekran yok: ${intent.label()} (${e.message})")
    false
} catch (e: SecurityException) {
    // Çözülen hedef exported=false olabiliyor: resolveActivity görüyor, açılmıyor.
    Log.w(TAG, "ekran açılamadı: ${intent.label()} (${e.message})")
    false
}

/**
 * Log satırının kimliği.
 *
 * `component` yazmak yetmiyor: hedeflerin çoğu action + `setPackage` ile kuruluyor, yani
 * `component` **null**. Bu projede logcat tek teşhis kaynağı (§7); "ekran açılamadı: null"
 * satırı bir sonraki oturumu hiçbir yere götürmez.
 */
internal fun Intent.label(): String = action ?: component?.flattenToShortString() ?: "?"

private const val TAG = "Proxcell"
