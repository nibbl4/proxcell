package com.nibbl4.proxcell.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Süreci "öldük mü" sorusunu sorabilecek kadar ayağa kaldıran iki sistem yayını.
 *
 * Manifestte **`enabled="false"`**; [DeathWatch.setReceiverEnabled] ile yalnız tünel
 * ayakta olması gerektiği sürece açık kalıyor. Gerekçesi orada.
 *
 * **İki yayın niçin bunlar.** İkisi de Android 8+'ın örtük yayın yasağının muaf
 * listesinde, yani manifest receiver'ı olarak hâlâ çalışıyorlar:
 *
 * - `BOOT_COMPLETED` — telefon yeniden başladığı için gittiyse, hemen söylenebiliyor.
 * - `ACTION_POWER_CONNECTED` — §7'nin sonucu *"şarjda kullanılacak bir uygulama"*, yani
 *   şarja takmak bu kullanıcının en sık yaptığı şey. Tespit gecikmesini saatlerden
 *   dakikalara indiren tek ucuz yol; periyodik alarm kurmanın pil maliyeti olmadan.
 *
 * **Burada mantık yok ve grup kurulmuyor.** Tek satır [DeathWatch]'a devrediyor; o da
 * bildirimi atıp receiver'ı kapatıyor. Dirilme reddedildi (kullanıcı kararı).
 */
class DeathWatchReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        // `goAsync()` kullanılmıyor: iş iki `SharedPreferences` okuması ve bir bildirim,
        // onReceive'in 10 saniyelik penceresine rahat sığıyor.
        DeathWatch.reportIfDied(context.applicationContext, notify = true)
    }
}
