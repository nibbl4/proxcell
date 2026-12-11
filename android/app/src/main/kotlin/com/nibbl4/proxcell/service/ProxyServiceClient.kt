package com.nibbl4.proxcell.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.engine.EngineHolder

/**
 * Köprünün yeni muhatabı: komutları servise, sorguları motora götürüyor.
 *
 * `ControlChannelHandler` [GroupController] arayüzüne karşı yazılmıştı ve arkasında kimin
 * durduğunu bilmiyor — Aşama 1'de `FakeGroupController`, Aşama 2-3'te doğrudan
 * `ProxcellEngine`, şimdi bu sınıf. **Dart tarafı değişmedi.**
 *
 * **Ayrım niçin böyle:**
 *
 * | Çağrı | Nereye | Niçin |
 * | --- | --- | --- |
 * | [start] | Servise Intent | Motor ancak süreç ön plana alındıktan **sonra** başlamalı; bu garantiyi yalnız servis verebiliyor |
 * | [stop] | Motora doğrudan + servisi durdur | Durdurma Intent teslimine bağımlı olmasın: servis ölü/dondurulmuş olsa bile grup kalkmalı |
 * | [currentState] ve diğer sorgular | Motora doğrudan, senkron | `MethodChannel` cevap bekliyor; `bindService` yolu ilk karede cevapsız kalırdı |
 */
class ProxyServiceClient(private val context: Context) : GroupController {

    override fun start() {
        // startForegroundService: servis `startForeground`'ı kendi onStartCommand'ında
        // hemen çağırıyor. Kullanıcı görünür bir ekrandan bastığı için arka plandan
        // başlatma kısıtlamasına girmiyoruz.
        ContextCompat.startForegroundService(context, ProxyForegroundService.startIntent(context))
    }

    override fun stop() {
        // Sıra bilinçli: motor önce durur (grup kalkar, son fark diske yazılır, Idle
        // yayınlanır), sonra servis kapanır. Tersi olursa durdurma, servisin Intent'i
        // işlemesine bağımlı hale gelirdi.
        EngineHolder.peek()?.stop()
        context.stopService(Intent(context, ProxyForegroundService::class.java))
    }

    override fun currentState(): Map<String, Any?> = EngineHolder.of(context).currentState()

    override fun settings(): Map<String, Any?> = EngineHolder.of(context).settings()

    override fun saveSettings(groupName: String, passphrase: String) =
        EngineHolder.of(context).saveSettings(groupName, passphrase)

    override fun powerSettings(): Map<String, Any?> = EngineHolder.of(context).powerSettings()

    override fun savePowerSettings(idleMinutes: Int, warnPercent: Int, stopPercent: Int) =
        EngineHolder.of(context).savePowerSettings(idleMinutes, warnPercent, stopPercent)

    override fun resetUsage() = EngineHolder.of(context).resetUsage()

    /**
     * **Bilerek boş — bu adımın özü bu satır.**
     *
     * Eskiden `MainActivity.onDestroy` buradan motoru yıkıyordu, yani ekran kapanınca
     * grup da proxy de gidiyordu. Artık motorun ömrü servise ait: Activity'nin ölmesi
     * tünele dokunmuyor. Activity'ye ait olan tek şey durum aboneliği ve onu `MainActivity`
     * kendisi `StateRelay`'den düşürüyor.
     */
    override fun dispose() = Unit
}
