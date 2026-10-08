package com.nibbl4.proxcell.permission

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.nibbl4.proxcell.bridge.SetupGateway

/**
 * §7'nin savunma katmanı 2: Samsung'un dört katmanından ikisine karşı tek çare.
 *
 * Aşama 4 / Adım 0 ön plan servisini getirdi ve **Doze**'u savuşturdu (`connectedDevice`
 * tipi zaman aşımlarının dışında). Kalan iki katman — "uygulamayı uyut" ve "adaptif pil" —
 * kodla aşılamıyor; ikisi de kullanıcının bir sistem ekranında işaretleme yapmasını
 * istiyor. Bu sınıfın tek işi o ekranlara **güvenilir biçimde** götürmek.
 *
 * **İki adım, iki ayrı güven seviyesi** (ayrıntı [SetupGateway] yorumunda):
 * muafiyet okunabiliyor, Samsung uyku listesi okunamıyor.
 *
 * **`startActivity` hiçbir dalda çıplak çağrılmıyor.** Buradaki Intent'lerin hepsi
 * başarısız olabilir — OEM muafiyet diyaloğunu kaldırmış olabilir, Samsung ekranı başka
 * bir cihazda hiç olmayabilir, çözülen bir hedef `exported=false` yüzünden açılmayabilir.
 * Yakalanmayan bir `ActivityNotFoundException` kurulum ekranında çökme demek olurdu; o
 * yüzden tek giriş noktası [launch] ve her dalın bir yedeği var.
 *
 * Prefs dosyası [NearbyWifiPermission] ile aynı (`proxcell.permissions`): ikisi de
 * "kurulumun neresindeyiz" bilgisini tutuyor, iki dosyaya bölmek teşhiste iki yere
 * bakmak demek.
 */
class BatteryExemption(private val activity: Activity) : SetupGateway {

    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun status(): Map<String, Any?> = mapOf(
        SetupGateway.Key.BATTERY_EXEMPT to isExempt(activity),
        SetupGateway.Key.SLEEP_STEP_DONE to prefs.getBoolean(KEY_SLEEP_DONE, false),
        SetupGateway.Key.SETUP_SEEN to prefs.getBoolean(KEY_SEEN, false),
        SetupGateway.Key.SLEEP_SCREEN_AVAILABLE to sleepIntents().isNotEmpty(),
    )

    /**
     * `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` — manifestteki
     * `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` izni **tam olarak bu satır için** var.
     *
     * İzinsiz yol (`ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`) kullanıcıyı listeye
     * atıyor ve uygulamayı kendi aratıyor; burada yedek olarak duruyor.
     */
    override fun openBatteryExemption() {
        val dialog = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.fromParts("package", activity.packageName, null))
        if (launch(dialog)) return
        Log.w(TAG, "muafiyet diyaloğu açılamadı — sistem listesine düşülüyor")
        if (launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return
        Log.w(TAG, "muafiyet listesi de açılamadı — uygulama ayarlarına düşülüyor")
        launch(appDetails())
    }

    override fun openAppSleepSettings(): Boolean {
        // Çözülmek açılmayı garanti etmiyor (exported=false): adaylar tek tek deneniyor.
        for (intent in sleepIntents()) if (launch(intent)) return true
        // Samsung ekranı yok ya da hiçbiri açılmadı: uygulama detay ayarları her cihazda
        // var ve pil bölümü oradan da geçiliyor. Dönüş `false` — ekran bunu yazıyor.
        launch(appDetails())
        return false
    }

    override fun markSleepStepDone(done: Boolean) {
        prefs.edit().putBoolean(KEY_SLEEP_DONE, done).apply()
    }

    override fun markSetupSeen() {
        prefs.edit().putBoolean(KEY_SEEN, true).apply()
    }

    /**
     * Samsung'un bakım ekranları — **bileşen adıyla değil, action'la.**
     *
     * İlk taslak `ComponentName` kullanıyordu; cihazın kendi `dumpsys package
     * com.samsung.android.lool` dökümü daha iyisini gösterdi: bu ekranların Device
     * Care'in kendi action'larıyla ve `category.DEFAULT` ile ilan edilmiş intent
     * filtreleri var, yani dışarıdan açılmak üzere tasarlanmışlar. Action sürümler
     * arasında sabit kalıyor, bileşen adı değişmiş (`...sm.ui.battery` →
     * `...sm.battery.ui`) — sabit isme güvenmek bir sonraki One UI'da sessizce yedeğe
     * düşmek olurdu.
     *
     * `setPackage`: hedef tek pakete sabitleniyor, yani seçici diyalog çıkmıyor.
     * `resolveActivity`'nin çalışması için o paket manifestte `<queries>` ile görünür
     * kılındı (Android 11+ paket görünürlüğü); yoksa ekran cihazda dururken `null`
     * dönerdi ve kurulum ekranı "bu cihazda yok" diye yanlış bilgi verirdi.
     */
    private fun sleepIntents(): List<Intent> = SLEEP_ACTIONS
        .map { Intent(it).setPackage(SAMSUNG_CARE) }
        .filter { activity.packageManager.resolveActivity(it, 0) != null }

    private fun appDetails(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", activity.packageName, null)
        }

    /** Tek `startActivity` noktası: her hata burada yutuluyor ve `false` olarak dönüyor. */
    private fun launch(intent: Intent): Boolean = try {
        activity.startActivity(intent)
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
     * `component` yazmak yetmiyordu: hedefler artık action + `setPackage` ile kuruluyor,
     * yani `component` **null**. Bu projede logcat tek teşhis kaynağı (§7); "ekran
     * açılamadı: null" satırı bir sonraki oturumu hiçbir yere götürmez.
     */
    private fun Intent.label(): String = action ?: component?.flattenToShortString() ?: "?"

    companion object {
        private const val TAG = "Proxcell"
        private const val PREFS = "proxcell.permissions"
        private const val KEY_SLEEP_DONE = "app_sleep_step_done"
        private const val KEY_SEEN = "setup_seen"

        /** Samsung Device Care. */
        private const val SAMSUNG_CARE = "com.samsung.android.lool"

        /**
         * Hedefliden genele. İkisi de test cihazında çözülüyor (test device / One UI, cihazın
         * `dumpsys package` dökümünden okundu — telefonda hiçbir şey değiştirilmedi):
         * ilki doğrudan "Arka planda kullanım sınırları → Uyuyan uygulamalar" sayfası,
         * yani kullanıcının işaretleme yapacağı tam ekran; ikincisi Pil ana sayfası,
         * yedek.
         */
        private val SLEEP_ACTIONS = listOf(
            "com.samsung.android.sm.ACTION_START_APP_POWER_MANAGEMENT_SETTING",
            "com.samsung.android.sm.ACTION_BATTERY",
        )

        /**
         * Muaf mıyız — **okuma yolu Activity istemiyor**, `Context` yeterli.
         *
         * Bilerek `companion`'da: Aşama 4 / Adım 2'nin periyodik sağlık kontrolü bunu
         * servis içinden çağıracak ("ayakta mıyım" sorusunun bir parçası), ve orada
         * Activity yok.
         */
        fun isExempt(context: Context): Boolean =
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }
}
