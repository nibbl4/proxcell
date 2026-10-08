package com.nibbl4.proxcell.bridge

/**
 * Hata kartlarındaki **çözüm düğmelerinin** açtığı sistem ekranları.
 *
 * [PermissionGateway] ve [SetupGateway] ile aynı kalıp: ekranı *açmak* Activity'ye bağlı
 * bir iş, kararı veren taraf arayüz. [ControlChannelHandler] Android API'si görmüyor.
 *
 * **Niçin ayrı bir port.** `SetupGateway` kurulum adımlarının (§7 savunma katmanı 2)
 * ekranları; buradakiler ise bir hatanın anındaki çözümü — Wi-Fi kapalıyken grup
 * kurulamıyor, hücresel veri yokken tünel işe yaramıyor. İkisi farklı anlarda ve farklı
 * sebeplerle açılıyor, aynı arayüzde toplamak ikisinin de adını yanlış yapardı.
 */
interface SystemScreenGateway {

    /**
     * Wi-Fi panelini açar — `Settings.Panel.ACTION_WIFI`.
     *
     * **Panel bilinçli:** kayan bir yüzey, kullanıcı uygulamadan çıkmıyor ve Wi-Fi'ı
     * orada açıyor. Radyoyu uygulama açamıyor (`setWifiEnabled` Android 10'dan beri
     * uygulamalar için no-op), o yüzden tek yapılabilecek doğru ekrana götürmek.
     */
    fun openWifiPanel()

    /**
     * İnternet panelini açar — `Settings.Panel.ACTION_INTERNET_CONNECTIVITY`.
     *
     * Hücresel veri anahtarı ve sinyal durumu burada görünüyor. "Veri kapalı" mı
     * "sinyal yok" mu olduğunu uygulama ek izin almadan güvenilir okuyamıyor; kullanıcı
     * bu ekranda bir bakışta görüyor.
     */
    fun openInternetPanel()
}
