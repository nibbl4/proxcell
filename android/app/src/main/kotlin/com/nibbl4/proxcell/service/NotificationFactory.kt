package com.nibbl4.proxcell.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.text.format.DateFormat
import com.nibbl4.proxcell.MainActivity
import com.nibbl4.proxcell.R
import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.engine.RunLedger
import java.util.Date

/**
 * Kalıcı bildirim — uygulama kapalıyken **tek teşhis yüzeyi.**
 *
 * ARCHITECTURE.md §7 bu uygulamanın işini "sessiz başarısızlığı önlemek" diye tanımlıyor:
 * proxy öldüğünde dizüstü internetini kaybeder ama kullanıcı anında anlamaz. Ekran
 * kapalıyken `_ProxyCard`'a bakılamadığı için aynı teşhisi bildirim taşıyor ve
 * **hangi koşulun düştüğünü** yazıyor — "çalışmıyor" demek teşhis değil.
 *
 * Metin mantığı bilerek ekrandaki `_ProxyCard._fault` ile aynı sırada: dinleyici yoksa
 * hücresel referansın durumu zaten önemsiz.
 */
class NotificationFactory(private val context: Context) {

    private val manager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * Üç kanalı kurar. Tekrar çağrılması zararsız — aynı id ile
     * `createNotificationChannel` mevcut kanalı günceller.
     *
     * **Niçin üç kanal.** Üç farklı iş var ve kullanıcının üçünü ayrı ayrı kısabilmesi
     * gerekiyor — ama en çok, **ölüm uyarısını kısmaması** gerekiyor. Tek kanalda
     * `IMPORTANCE_LOW` kalıcı bildirime doğru, "tünel koptu"ya yanlış: sessiz ve
     * heads-up'sız bir ölüm uyarısı §7'nin sessiz başarısızlığının başka kılığı olurdu.
     * Ters yön de geçerli: saatlerce duran bir göstergeyi `HIGH` yapmak kullanıcıyı
     * kanalı tamamen kapatmaya iter ve uyarıyı da beraberinde götürür.
     */
    fun ensureChannels() {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                "Proxy servisi",
                // Ses ve titreşim yok: bu bir uyarı değil, gösterge; saatler boyu duracak.
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Tünel ayakta olduğu sürece görünen kalıcı bildirim"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERT,
                "Tünel koptu",
                // Sesli ve heads-up: kullanıcı bunu kaçırırsa dizüstü sessizce
                // internetsiz kalıyor ve §7'nin önlemek istediği hal geri geliyor.
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description =
                    "Tünel beklenmedik şekilde kapandığında verilen uyarı. " +
                        "Kapatılırsa tünelin koptuğunu söyleyen hiçbir şey kalmaz."
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_NOTICE,
                "Otomatik kapanma",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description =
                    "Boşta kalma ve pil eşiği haberleri. Kapatılırsa tünelin niçin " +
                        "kapandığı yalnız uygulama ekranında görünür."
            },
        )
    }

    /** Bildirimi yeniden çizer. Servis `startForeground`'dan sonra bunu kullanıyor. */
    fun notify(notification: Notification) = manager.notify(NOTIFICATION_ID, notification)

    /**
     * @param state `StateRelay`'in son durumu; servis daha hiç yayın görmediyse null.
     * @param sessionBytes bu oturumda taşınan toplam bayt; null ise satır yazılmıyor.
     * @param notes politika katmanlarının eklediği satırlar (pil seviyesi, yaklaşan
     *   boşta kapanma). Metni **politika üretiyor**, bu sınıf değil: eşiği ve histerezisi
     *   bilen taraf `BatteryPolicy`/`IdleShutdownWatcher`, burada onların kopyasını
     *   tutmak iki yerin zamanla ayrışması olurdu. Boş liste normal hal — bildirim
     *   dar kalıyor.
     */
    fun build(
        state: Map<String, Any?>?,
        sessionBytes: Long?,
        notes: List<String> = emptyList(),
    ): Notification {
        val ready = isTunnelReady(state)
        val detail = if (ready) readyLine(state) else fault(state)
        val usage = sessionBytes?.takeIf { it > 0 }?.let { " · ${formatBytes(it)}" } ?: ""
        // Notlar ikinci satıra: ilk satır "nerede ne çalışıyor", notlar "neyin
        // değişmek üzere olduğu". Tek satıra katlamak ikisini de okunmaz yapıyordu.
        val extra = if (notes.isEmpty()) "" else "\n" + notes.joinToString("\n")

        return Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_proxcell_notification)
            .setContentTitle(if (ready) "Proxcell — tünel hazır" else "Proxcell — tünel hazır değil")
            // Katlanmış halde notların ilki görünüyor; tamamı açılınca okunuyor.
            .setContentText(notes.firstOrNull() ?: (detail + usage))
            // Uzun teşhis metni tek satıra sığmıyor; açılınca tamamı okunabilsin.
            .setStyle(Notification.BigTextStyle().bigText(detail + usage + extra))
            .setContentIntent(openApp())
            .addAction(stopAction())
            // Kullanıcı kaydırarak atamasın: servis ayakta olduğu sürece bildirim de
            // ayakta kalmalı, yoksa "çalışıyor mu" sorusunun cevabı kaybolur.
            //
            // **Tek başına yetmiyor.** Android 13'ten beri ön plan servisi bildirimleri
            // kaydırılarak atılabiliyor; `setOngoing` artık atılmayı engellemiyor, yalnız
            // bildirimi sıralamada sabitliyor. Yasaklamak mümkün değil — altındaki
            // [dismissed] bu yüzden var: atıldığı an geri konuyor.
            .setOngoing(true)
            .setDeleteIntent(dismissed())
            // Zaman damgası bir olay bildirimi izlenimi veriyor; bu bir gösterge.
            .setShowWhen(false)
            .build()
    }

    /**
     * "Tünel koptu" — ölüm tespitinin tek görünür çıktısı (§7 savunma katmanı 3).
     *
     * **Olay bildirimi, gösterge değil.** Üç bayrak kalıcı bildirimin tersi:
     * `setOngoing(false)` (kullanıcı atabilir — bu bir haber, silinmesi bilgi kaybı
     * değil), `setAutoCancel(true)` (dokununca gidiyor), `setShowWhen(true)` (zaman
     * damgası burada **anlamlı**; 4601'de bilerek kapalı).
     *
     * **Eylem düğmesi bilerek yok.** Bildirimden Başlat koymak, reddedilen "otomatik
     * dirilme" kararının tek dokunuşluk hali olurdu: kullanıcı o an telefonun yanında
     * olmayabilir ve grubu kurmak radyoyu açmak demek. Gövdeye dokunmak uygulamayı
     * açıyor, karar orada veriliyor.
     */
    fun deathAlert(death: RunLedger.Death) {
        val clock = DateFormat.getTimeFormat(context)
        val at = death.lastAliveWall.takeIf { it > 0 }?.let { clock.format(Date(it)) }
        val text = when {
            death.rebooted ->
                "Telefon yeniden başladığı için tünel kapandı. Dizüstü internetsiz kaldı."
            at != null ->
                "Erişim noktası $at civarında kapandı — dizüstü internetsiz kaldı. " +
                    "Yeniden açmak için dokun."
            // Nabız hiç yazılmamış: tünel bir dakika dolmadan öldü.
            else ->
                "Erişim noktası beklenmedik şekilde kapandı — dizüstü internetsiz kaldı. " +
                    "Yeniden açmak için dokun."
        }
        val notification = Notification.Builder(context, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_proxcell_notification)
            .setContentTitle("Proxcell — tünel koptu")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setOngoing(false)
            .setAutoCancel(true)
            .setShowWhen(true)
            .build()
        manager.notify(ALERT_ID, notification)
    }

    /**
     * Boşta/pil haberi — hata değil, haber.
     *
     * **Tek id bilerek:** "2 dakika içinde kapanacak" ile "boşta kaldığı için kapandı"
     * aynı bildirimi **değiştiriyor**, iki satır birikmiyor. Kullanıcı bildirim
     * gölgesinde bir olayın geçmişini değil, son halini okumak istiyor.
     */
    fun notice(title: String, text: String) {
        val notification = Notification.Builder(context, CHANNEL_NOTICE)
            .setSmallIcon(R.drawable.ic_proxcell_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setOngoing(false)
            .setAutoCancel(true)
            .setShowWhen(true)
            .build()
        manager.notify(NOTICE_ID, notification)
    }

    /**
     * Bekleyen haberi kaldırır — trafik geri geldiğinde ya da yeni bir oturum açılırken.
     *
     * Olmazsa "2 dakika içinde kapanacak" uyarısı, kapanma iptal edildikten sonra da
     * bildirim gölgesinde asılı kalırdı: yanlış bilgi, yani teşhisin tersi.
     */
    fun cancelNotice() = manager.cancel(NOTICE_ID)

    /** Ekrandaki `isTunnelReady` ile aynı üç koşul: grup + dinleyici + hücresel. */
    private fun isTunnelReady(state: Map<String, Any?>?): Boolean {
        if (state == null) return false
        return state[Channels.StateKey.STATUS] == Channels.Status.ACTIVE &&
            state[Channels.StateKey.PROXY_STATUS] == Channels.ProxyStatus.LISTENING &&
            state[Channels.StateKey.CELLULAR_READY] == true
    }

    /** Dizüstüne girilecek satır — adres ve portlar durumdan geliyor, hardcode değil. */
    private fun readyLine(state: Map<String, Any?>?): String {
        val address = state?.get(Channels.StateKey.OWNER_ADDRESS) as? String
        val port = state?.get(Channels.StateKey.PROXY_PORT) as? Int
        val httpPort = state?.get(Channels.StateKey.PROXY_HTTP_PORT) as? Int
        val ssid = state?.get(Channels.StateKey.SSID) as? String
        val socks = if (address != null && port != null) "SOCKS5 $address:$port" else "SOCKS5 hazır"
        // HTTP portu açılamadıysa satır hiç yazılmıyor; bildirim dar, ekran ayrıntıyı veriyor.
        val http = if (address != null && httpPort != null) " · HTTP $address:$httpPort" else ""
        return if (ssid == null) socks + http else "$ssid · $socks$http"
    }

    /**
     * Üç koşuldan **hangisi** düştü.
     *
     * Sıra `_ProxyCard._fault` ile birebir: grup yoksa proxy'nin durumu önemsiz,
     * dinleyici yoksa hücresel referansın durumu önemsiz.
     */
    private fun fault(state: Map<String, Any?>?): String {
        if (state == null) return "Motor henüz durum bildirmedi."
        return when (state[Channels.StateKey.STATUS]) {
            Channels.Status.IDLE -> "Grup kapalı."
            Channels.Status.STARTING -> "Grup kuruluyor…"
            // Mesaj Adım 1b'den beri **tam bir insan cümlesi** ("Wi-Fi kapalı. Açınca…"),
            // ham `reasonName` değil: önüne "Grup kurulamadı:" eklemek fazlalık olurdu.
            Channels.Status.FAILED ->
                state[Channels.StateKey.ERROR] as? String ?: "Grup kurulamadı."
            else -> proxyFault(state)
        }
    }

    private fun proxyFault(state: Map<String, Any?>): String = when {
        state[Channels.StateKey.PROXY_STATUS] == Channels.ProxyStatus.FAILED ->
            "Dinleyici açılamadı: ${state[Channels.StateKey.PROXY_ERROR] ?: "bilinmeyen hata"}"

        state[Channels.StateKey.PROXY_STATUS] != Channels.ProxyStatus.LISTENING ->
            "Dinleyici henüz açık değil."

        state[Channels.StateKey.CELLULAR_READY] != true -> {
            // cellularInterface'in asıl işi bu satır: "internet çalışmıyor"u adb kablosu
            // olmadan okunabilir bir şeye çeviriyor (§4.4).
            val iface = state[Channels.StateKey.CELLULAR_IFACE] as? String
            "Hücresel ağ yok — dış bağlantılar açılamıyor." +
                if (iface == null) "" else " Arayüz: $iface."
        }

        else -> "Grup ayakta değil."
    }

    /**
     * Kullanıcı bildirimi kaydırdığında (ve "Tümünü temizle"de) servise haber verir.
     *
     * **Niçin gerekiyor.** Bildirim, uygulama kapalıyken tek teşhis yüzeyi (§7). Silinince
     * tünelin açık olduğu unutuluyor ve pil ile veri sessizce akmaya devam ediyor —
     * kullanıcının bildirdiği belirti tam olarak bu. Servis bu Intent'i alınca bildirimi
     * anında geri koyuyor, yani **durdurmadan silmek mümkün olmuyor**; kaldırmanın tek
     * yolu "Durdur" eylemi.
     *
     * Dakikalık servis tick'i de bildirimi yeniden çiziyordu, yani geri gelme davranışı
     * zaten vardı; bu Intent gecikmeyi bir dakikadan sıfıra indiriyor.
     */
    private fun dismissed(): PendingIntent = PendingIntent.getService(
        context,
        REQUEST_DISMISS,
        ProxyForegroundService.dismissIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Gövdeye dokunma: uygulamayı öne getiriyor. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * "Durdur" — uygulamayı açmadan kapatma yolu.
     *
     * Ölçüm açısından da gerekli: ekran kapalı turunu bitirmek için uygulamayı öne
     * getirmek, tam olarak ölçülen koşulu bozmak olurdu.
     */
    private fun stopAction(): Notification.Action = Notification.Action.Builder(
        // Icon null da kabul ediliyor ama sürümler arasında farklı davranıyor; mevcut
        // vektörü vermek bedava.
        Icon.createWithResource(context, R.drawable.ic_proxcell_notification),
        "Durdur",
        PendingIntent.getService(
            context,
            REQUEST_STOP,
            ProxyForegroundService.stopIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ),
    ).build()

    /**
     * `lib/shared/format.dart`'ın Kotlin karşılığı. **1000 tabanı bilinçli:** operatörün
     * ve işletim sistemlerinin veri kotasında kullandığı taban bu (1 GB = 10⁹). Ekranla
     * aynı sayıyı göstermesi gerekiyor, yoksa iki yüzey çelişir.
     */
    private fun formatBytes(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("kB", "MB", "GB", "TB")
        var value = bytes / 1000.0
        var unit = 0
        while (value >= 1000 && unit < units.size - 1) {
            value /= 1000
            unit++
        }
        return if (value < 10) "%.1f %s".format(value, units[unit])
        else "%.0f %s".format(value, units[unit])
    }

    companion object {
        /** Servis `startForeground`'da aynı id'yi kullanıyor. */
        const val NOTIFICATION_ID = 4601

        /** "Tünel koptu" — ön plan bildirimini kirletmiyor (o anda 4601 zaten yok). */
        private const val ALERT_ID = 4602

        /** Boşta/pil haberleri — **tek id**, son hal eskisini değiştiriyor. */
        private const val NOTICE_ID = 4603

        private const val CHANNEL_SERVICE = "proxcell.service"
        private const val CHANNEL_ALERT = "proxcell.alert"
        private const val CHANNEL_NOTICE = "proxcell.notice"

        private const val REQUEST_OPEN = 1
        private const val REQUEST_STOP = 2
        private const val REQUEST_DISMISS = 3
    }
}
