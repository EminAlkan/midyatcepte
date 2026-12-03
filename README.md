# Midyat Cepte (Android)

Midyat'ın dijital rehberi. Web sürümü `app/src/main/assets/index.html` içinde; `android-bridge.js`
paylaşma, dosya kaydetme, kamera, konum ve bildirimleri telefona bağlar.

Bildirimler:
- Uygulama açıkken / yeni kapatılmışken: sayfanın canlı dinleyicileri anında bildirim gösterir.
- Uygulama kapalıyken: `PollWorker` yaklaşık 15 dakikada bir Firebase'i kontrol eder
  (toplu bildirim, duyuru, acil kan, kayıp ilanı, yeni mesaj, yönetici işleri).

Her `main` güncellemesinde GitHub Actions derler ve **Releases** bölümüne `.apk` (test) ve `.aab` (Play) koyar.
