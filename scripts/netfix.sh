#!/bin/bash
# Proxcell — "Mac internetsiz kaldı" komutu. İdempotent, her an koşulabilir.
#
# Mac Proxcell grubuna katıldığında internetini kaybediyor. Test betikleri çıkışta kendi
# geri dönüşünü yapıyor ama betik öldürülürse (ya da bu makinedeki oturum koptuğu için
# yarıda kalırsa) Mac grupta kalıyor. Bu betik o durumun tek komutluk cevabı — ve
# `mac_guard`'ın bekçi süreci de bunu çağırıyor.
#
# Kullanım: scripts/netfix.sh
set -u
. "$(dirname "$0")/lib/macnet.sh"
echo "netfix: $(date +%H:%M:%S) — ev ağına dönülüyor ($HOME_SSID)"
mac_restore
