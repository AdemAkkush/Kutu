# Kutu — çok sağlayıcılı Android yapay zekâ sohbet uygulaması

NVIDIA Build'deki (build.nvidia.com) modelleri kullanarak sohbet etmenizi sağlayan, hafızalı bir Android uygulaması.
Kotlin + Jetpack Compose (Material 3) ile yazıldı; `https://integrate.api.nvidia.com/v1` OpenAI uyumlu uç noktasını kullanır.

## Sağlayıcılar

Kutu, sohbet API'si OpenAI biçimiyle (`/chat/completions`) uyumlu sağlayıcılarla çalışır. Ayarlar → **Sağlayıcılar**
bölümünden istediklerinize anahtar ekleyin; model seçicide sağlayıcılar arasında geçiş yapılır ve her sohbet kendi
sağlayıcısını/modelini hatırlar.

| Sağlayıcı | Not |
|---|---|
| NVIDIA Build | Ücretsiz katman; yapay zekâ seslendirmesi (Riva) de bu anahtarı kullanır. Yetenek etiketleri ve emekli model süzme yalnızca burada katalogdan gelir. |
| OpenRouter | Tek anahtarla Claude, GPT, Gemini, Llama… |
| Groq, Google Gemini, OpenAI, Mistral, DeepSeek, xAI, Together AI, Cerebras | Hazır tanımlı adresler. |
| Qwen4 (ev bilgisayarı) | Evdeki bilgisayarda çalışan yerel model; uygulamadan başlatılıp durdurulur (aşağıya bakın). |
| Özel / yerel sunucu | Ollama, LM Studio, vLLM vb. için kendi adresiniz (anahtar isteğe bağlı). |

- **Canlı doğrulama yalnızca NVIDIA Build ile yapıldı.** Diğer sağlayıcılar aynı protokolü kullanır ve sahte sunucuyla
  test edilmiştir, ancak gerçek anahtarlarla denenmemiştir.
- Anthropic'in kendi API'si OpenAI biçiminde olmadığından doğrudan eklenmedi; Claude modellerine **OpenRouter** üzerinden ulaşılır.
- `max_tokens` yerine `max_completion_tokens` isteyen ya da `temperature` kabul etmeyen modellerde istek otomatik onarılıp yinelenir.
- Yerel sunuculara (`http://192.168.…`) bağlanabilmek için uygulamada şifresiz HTTP'ye izin verilir; hazır sağlayıcıların hepsi HTTPS'tir.

### Qwen4 — ev bilgisayarındaki yerel model

Ayarlar → **API Sağlayıcıları → Qwen4 (ev bilgisayarı)**: bilgisayarda `qwen4 ag` komutunun yazdığı adres
(dışarıdan Tailscale `100.x.x.x`, evde Wi-Fi adresi; port yazılmazsa 8091) ve `qwen4 ag anahtar` anahtarı girilir.

- **Başlat / durdur uygulamadan:** sohbet üst çubuğundaki durum çipi (🟢 açık · 🔴 kapalı · 🟡 başlıyor) ve model seçicideki panel. İş bitince *Durdur* GPU'yu boşaltır.
- **Kapalıyken mesaj gönderilirse** "Başlatılıp gönderilsin mi?" sorulur; model hazır olunca (20–60 sn) mesaj kendiliğinden gider. Yanıt "Qwen4 kapalı" hatası verirse kartta *Başlat ve tekrar dene* çıkar.
- **Unutursanız kendiliğinden kapanır:** uygulamadan başlatılan model, seçilen süre (varsayılan 15 dk) boyunca istek gelmezse bilgisayar tarafında kapatılır; bilgisayarda elle başlatılana dokunulmaz.
- **Bağlantıyı sına** sorunu adım adım gösterir: adres → bilgisayara ulaşma (Tailscale/uyku) → anahtar → model → sohbet uç noktası.
- Bilgisayar tarafı: `~/.local/share/qwen4-ag/proxy.py` (anahtarlı aracı, `/kontrol/*` uç noktaları), `qwen4-ag.service` (açıkken uyku engellenir).

### Ajan döngüsü ve dayanıklılık (1.7)

- **Derle → kur → dene:** `android_run` aracı projeyi Termux'ta derler, APK'yı ADB ile kurar, açar ve çökme olursa logcat yığınını getirir; derleme hatasında yalnızca hata satırları döner. Proje kontrolleri → "Derle ve telefonda dene".
- **Yedek model:** görev ortasında model hata verirse (kota, sunucu hatası, kaldırılmış model) ajan yedek modelle kaldığı yerden sürer. Ayarlar → Ajan → Model Dayanıklılığı'ndan bir modeli akış, araç çağırma ve görsel girdi için sınayabilirsiniz.
- **Turu incele:** bir turda değişen tüm dosyalar tek sayfada (tur öncesi → şimdi farkı); "Hepsini geri al" ya da bağlı depoya "Onayla ve gönder".
- **Bildirimler:** uygulama arka plandayken görev bitince ya da ajan onay beklerken bildirim gelir; onay bildirimden verilebilir.
- **Harcama sınırı:** günlük ve sohbet başına token, günlük dolar sınırı; %80'de uyarı, aşılınca görev durur. Ayarlar → Ajan → Harcama'da bugün / 7 gün / 30 gün özeti ve en çok harcayan sohbetler.
- **Gemini düzeltmesi:** araç çağrılarında "thought_signature eksik" (400) hatası giderildi.
- **Yeni ücretsiz sağlayıcılar:** Z.AI (GLM Flash), SambaNova, Cloudflare Workers AI, Cohere, LLM7; listede "Ücretsiz" rozeti.

### Termux ve sade sohbet ekranı (1.6)

- **Tek dokunuşla kurulum/güncelleme:** Ayarlar → Termux'taki tanılamada kırmızı her adımın yanında düzeltme düğmesi var (köprüyü kur/güncelle, depolama izni).
- **Proje Termux klasöründe çalışır:** Komutlar `~/kutu-projects/<proje>` aynasında çalışır; değişen dosyalar önce gönderilir, komutun değiştirdikleri projeye geri yazılır. `./gradlew` izin hatası ve depolama izni sorunu ortadan kalkar; `build/` gibi çıktılar aynada kalır.
- **Canlı komut çıktısı (köprü v6):** Termux komutunun çıktısı araç kartında satır satır akar; **Durdur** ile yalnızca komut durdurulur, ajan devam eder.
- **Uygulama içi terminal:** Proje kontrolleri → Terminal. Komut çalıştırma, hazır ortamlar (Android: JDK 17 + Gradle + SDK 35, Node.js, Python, temel araçlar) ve arka plan süreçleri tek ekranda.
- **Sade sohbet ekranı:** Tek satırlık proje şeridi, katlanır ajan adımları (`6 adım · 1 hata · +24 −1 · 43K token`), ince düşünce satırı, giriş alanında Ajan/Plan seçici.

Güncellemeden sonra Ayarlar → Termux → "Köprüyü güncelle"ye bir kez dokunun (v6).

### Token tasarrufu 2 (1.5)

- **Önbellek dostu bağlam:** bütçe dolana kadar konuşmaya hiç dokunulmaz (yalnızca eklenir), dolunca tek seferde bütçenin yarısına sıkıştırılır. Böylece OpenRouter/DeepSeek/OpenAI önbelleği her adımda isteğin büyük kısmını ucuza sayar. Ajan sistem mesajındaki dakikalı saat kaldırıldı (önbelleği her turda bozuyordu).
- **Araçlar gerektikçe yüklenir:** her istekte 52 yerine 20 temel araç gider (araç tanımları ~8K → ~3K token). GitHub, ADB, arka plan süreçleri, web, beceriler, hafıza ve MCP grupları model `load_tools` ile isteyince (ya da doğrudan çağırınca) eklenir.
- **Daha az adım:** `read_file(paths=[...])` ile tek çağrıda birden çok dosya; sistem talimatı paralel çağrıları, önce aramayı, cerrahi düzenlemeyi ve doğrulamayı sona bırakmayı öğretir; daha kısa.
- **Alt ajanlar:** kendi bağlam bütçeleriyle (24K) çalışır, istenirse arka plan modeliyle; harcamaları tur toplamına eklenir.
- **Görünürlük:** akışta `stream_options.include_usage` istenir (desteklemeyen sağlayıcıda kendiliğinden kapanır); tur özetinde toplam token, önbellek isabet oranı ve OpenRouter maliyeti görünür.

### Token tasarrufu (1.4)

- **Neden çok token harcanıyordu?** Ajan her adımda konuşmanın *tamamını* (sistem talimatı + ~50 araç tanımı ≈ 10K token + o ana kadarki tüm araç çıktıları ve yazılan dosya içerikleri) yeniden gönderir. Toplam harcama adım sayısının karesiyle büyür: 40–50 adımlık bir görev kolayca milyonlarca token eder. Hafıza (en fazla 6000 karakter) asıl neden değildir.
- **Ajan bağlam bütçesi** (Ayarlar → Ajan, varsayılan 32K): son 4 adım dışındaki büyük araç çıktıları ve `write_file`/`edit_file` argümanları kısaltılır (JSON geçerli kalır); bütçe yine aşılırsa en eski adımlar (çağrı + yanıt birlikte) tek satırlık nota çevrilir. Sistem mesajı, sohbet geçmişi ve son adımlar korunur.
- Araç çıktısı üst sınırı 24K → 16K karakter.
- **Token göstergesi:** canlı adım satırında ve tur özetinde harcanan token görünür. Sağlayıcı akışta `usage` bildirirse gerçek değer, bildirmezse tahmin kullanılır.

### Güvenilirlik güncellemesi (1.3)

- **Termux köprüsü v2:** zaman aşımında komut ve tüm alt süreçleri (gradle, node…) birlikte sonlandırılır, kısmi çıktı korunur; büyük çıktılar (ekran görüntüsü) taşınabilir; `allow-external-apps = false` satırı artık düzeltilir. Ayarlar → Termux → **Bağlantıyı sına** sorunu adım adım gösterir (kurulu mu, izin, köprü, anahtar, sürüm). Eski köprü algılanınca güncelleme istenir.
- **ADB:** ekran görüntüsü eski köprüde 16 KB'de kesilip bozuk görüntü "başarılı" sayılıyordu, düzeltildi; `adb` doğrulaması önbelleğe alındı (her araç çağrısında bir tur daha az); port değişince kalan eski "offline" kayıtlar temizlenir.
- **Ajan araç çağrıları:** adı/argümanı her akış parçasında tekrar gönderen sağlayıcılar, `index` göndermeyenler, argümanı nesne olarak gönderenler (Ollama vb.), ```json çitli / çift kodlanmış / kesilmiş argümanlar, `functions.read_file` gibi ad varyasyonları onarılır. Bilinmeyen araçta en yakın ad önerilir; aynı hatalı çağrı 3 kez tekrarlanınca model uyarılır. Yedek (metin) kipte `<function=…>`, `[TOOL_CALLS]` ve ```json biçimleri de tanınır.
- **Başka cihazlara kablosuz ADB:** eşleştirme artık hedef cihazın kendi IP'sine yapılır; seçili cihaz korunur (her zaman bu telefona dönülmez); ağdaki tüm cihazlar listelenir, dokunarak bağlanılır ve etkin cihaz seçilir. Yalnızca IP girilirse 5555 varsayılır (eski cihazlar/TV). Bağlantı hataları nedenleriyle açıklanır (izin bekliyor, eşleştirilmemiş, port kapalı, AP izolasyonu…).
- **USB (OTG kablo) ile ADB:** Termux gerektirmeyen, uygulama içi ADB istemcisi (RSA yetkilendirme dahil). Ayarlar → ADB → *USB (OTG Kablo)*: izin ver & bağlan. Tüm ajan ADB araçları (APK kurma, logcat, ekran görüntüsü, UI ağacı, shell) USB cihazda da çalışır. APK kurulumu Android 7+ hedef ister.
- **Sohbet ekranı:** hatalar türüne göre (anahtar, istek sınırı, model yok, bağlam taştı, Termux, ADB, ağ, zaman aşımı…) ayrı simge, açıklama ve doğru eylemle gösterilir: *Ayarları aç*, *Sohbeti sıkıştır*, 429'da geri sayımlı *Tekrar dene*. Çevrimdışıyken üstte uyarı şeridi çıkar.

### Bu sürümde gelenler (1.1)

- Yeni görünüm: marka renkleri, koyu/açık tema, isteğe bağlı duvar kâğıdı renkleri, renkli kod blokları, tarihe göre gruplanan sohbet listesi.
- **Başka modelle yanıtla**: bir yanıtı farklı sağlayıcı/modelle yeniden üretin; sürümler arasında geçin ve karşılaştırın.
- Yanıt başlığında model, sağlayıcı ve süre.
- Başka uygulamalardan **Paylaş → Kutu** ile metin, resim ve dosya gönderme.
- Tablo → CSV paylaşımı, dokunsal geri bildirim, boş ekranda öneri kartları.

## Özellikler

**Sohbet**
- Akışlı (canlı yazılan) yanıtlar, **Durdur** düğmesi
- Markdown: başlıklar, listeler, tablolar, alıntılar, kod blokları (dil etiketi + kopyala düğmesi), bağlantılar
- Yanıtı yeniden üretme, kendi mesajını **düzenleyip yeniden gönderme**, kopyalama, paylaşma
- Düşünen modeller (`reasoning_content` ya da `<think>…</think>`) için açılır/kapanır "Düşünce süreci" bölümü
- Sohbet başına model seçimi, sohbet başına sistem istemi
- Hata durumunda anlaşılır mesajlar (401/404/429…) ve "Tekrar dene"
- Bir sohbeti Markdown olarak paylaşma

**Ekler ve ses**
- **Resim ekleme:** galeriden (6'ya kadar) ya da kameradan; görsel anlayan modellere sorulabilir (`gemma-4-31b-it`, `llama-3.2-90b-vision`, `nemotron-3.5-super-vl`, `minimax`…). Resimler gönderilmeden önce 1536 px'e küçültülür, EXIF yönüne göre döndürülür
- **Metin/kod dosyası ekleme:** içeriği mesaja eklenir; ikili dosyalar reddedilir, çok uzun dosyalar kesilir
- **Sesle yazma:** mikrofon düğmesi (cihazın konuşma tanıması); **sesli okuma:** yanıtın altındaki hoparlör düğmesi (Markdown/kod blokları okunmaz)

**Belgeler (PDF, Excel, Word, PowerPoint)**
- + menüsünden **Belge** ekleyin: PDF, `.xlsx`, `.docx`, `.pptx`, CSV ve her türlü metin/kod dosyası. Metin cihazda çıkarılır (PDF için PDFBox, Office dosyaları için ZIP+XML); dosyanız bu amaçla ayrıca bir yere yüklenmez
- Excel: her sayfa CSV'ye çevrilir; tarih biçimli hücreler gerçek tarih olarak okunur, formül sonuçları, boş hücreler ve zengin metin korunur
- **Uzun belgeler:** belge bağlama sığmıyorsa her soruda, sorunuzla en ilgili bölümler (sayfa/slayt etiketleriyle) seçilir; böylece yüzlerce sayfalık bir PDF'de bile "87. sayfadaki fatura vadesi kaç gün?" diye sorabilirsiniz
- **Taranmış PDF** (metin katmanı yok): ilk 6 sayfa resim olarak eklenir, görsel anlayan bir model okur
- Yanıttaki bir **tabloyu** altındaki düğmeyle CSV/Excel olarak paylaşabilirsiniz
- Eski `.xls/.doc/.ppt` biçimleri desteklenmez (`.xlsx/.docx/.pptx` olarak kaydedin)

**Yapay zekâ ile seslendirme**
- Yanıtın altındaki hoparlör düğmesi, NVIDIA'nın **Chatterbox** (Türkçe dahil 23 dil) ve **Magpie** (12 dil, 10 konuşmacı) modelleriyle okur; parça parça sentezlenir, ilk parça çalarken sonrası üretilir
- **Metin uzunluğu:** Chatterbox sunucuda tek istekte en fazla 500 karakter kabul eder (ölçüldü; Türkçe konuşan başka NVIDIA modeli yok). Uygulama uzun metni cümle sınırlarında 470 karakterlik parçalara böler, bu yüzden okunabilecek uzunluk sınırsızdır. Magpie'de pratikte sınır yoktur (6000 karakter denendi), 2500 karakterlik parçalar kullanılır
- **Akışlı sentez:** ses üretildikçe çalınır; ilk ses ~0,5 saniyede başlar, sonraki parçalar önceden üretilir
- **Hız ve ton:** Ayarlar'da konuşma hızı (0,5×–2×) ve ses tonu (daha kalın / daha ince) iki motor için de çalışır. Hız değişince ses tonu bozulmaz: akışlı WSOLA zaman ölçekleme ve yeniden örnekleme uygulama içinde yapılır (sunucunun SSML hız desteği güvenilmez olduğu için). Gerçek Türkçe kayıtta doğrulandı: 1,5× hızda süre 3,7→2,5 sn, perde aynı, Whisper cümleyi aynen çözüyor
- **Türkçede tek ses:** NVIDIA'nın Türkçe modeli (Chatterbox) yalnızca tek erkek ses sunar; konuşmacı seçimi ve ses klonlama bu servisde yoktur. Magpie konuşmacıları yalnızca Magpie'nin okuduğu dillerde (İngilizce vb.) etkilidir. Türkçede farklı ses için "Türkçeyi cihaz sesiyle oku" açılır ve cihazın Türkçe sesleri arasından seçim yapılır (dinleme düğmesiyle)
- Dil metinden otomatik algılanır; Türkçe → Chatterbox, İngilizce vb. → Magpie. Hata olursa otomatik cihaz sesine geçer. Ayarlar'dan motor, model ve konuşmacı seçilir, "Sesi dene" düğmesi vardır
- Sesler, NVIDIA'nın Riva gRPC servisinden (`grpc.nvcf.nvidia.com`) gelir; bu sade istemci OkHttp üzerinde, ağır gRPC kütüphaneleri olmadan yazıldı

**Kişilikler ve şablonlar**
- 6 hazır kişilik (kod asistanı, çevirmen, editör, öğretmen, özetleyici, sohbet arkadaşı) + kendi kişiliklerin (ad, simge, sistem istemi, isteğe bağlı model)
- Yeni sohbet ekranından tek dokunuşla kişilikle başla; kişilik sohbet başlığında görünür
- ✨ düğmesiyle hızlı komut şablonları (hazır + kendi şablonların)

**Yönetim**
- Yeniden üretince eski yanıt silinmez: **‹ 2/3 ›** ile sürümler arasında gez
- Tek mesajı silme, sohbet içinde arama (sonuçlar arasında gezinme)
- **Yedekleme:** tüm sohbetler, ekler, hafıza, kişilikler ve şablonlar tek ZIP dosyasına aktarılır / geri yüklenir (tekrar içe aktarmak kopya oluşturmaz; API anahtarı yedeğe girmez)

**Arka planda kesintisiz çalışma**
- Yanıt hazırlanırken başka uygulamaya geçebilirsiniz: üretim sürerken bildirimli bir **ön plan servisi**, kısmi uyku kilidi ve Wi-Fi kilidi uygulamayı canlı tutar (bitince kapanır; bildirimdeki "Durdur" ile iptal edilebilir). Android 13+ için ilk gönderimde bildirim izni istenir; reddedilse de üretim sürer
- Bağlantı yine de koparsa (ağ değişimi, proxy, sistem) **otomatik yeniden denenir** (3 kez, giderek artan bekleyişle): yanıt hiç başlamadıysa baştan, yazılmışsa **kaldığı yerden** sürdürülür; yarım yanıt her denemede kaydedilir
- Akış `[DONE]`/`finish_reason` olmadan kapanırsa artık "tamamlandı" sayılmaz, kopma olarak ele alınır (önceden yarım yanıt sessizce kaydedilebilirdi)
- Tüm denemeler tükenirse ya da süreç sistem tarafından öldürülürse yarım yanıt korunur ve **"Devam et"** düğmesi çıkar
- Ayarlar'da pil kısıtlaması durumu görünür; agresif pil yönetimli telefonlarda Kutu'yu muaf tutmak için sistem ekranına kısayol vardır

**Model seçimi — yeteneğe göre gruplama**
- API'den canlı model listesi (`/v1/models`) + NVIDIA'nın herkese açık kataloğu (build.nvidia.com) birleştirilir
- Filtre çipleri: ⭐ Favoriler, 👁 Görsel, 🧠 Düşünen, 💻 Kod, 🌍 Çeviri, 📄 Belge, ⚡ Hızlı, 🛠 Ajan; her modelde rozetler görünür, popüler olanlar üstte sıralanır
- **Çalışmayan modeller ayıklanır:** `/v1/models` listesindeki modellerin yaklaşık yarısı gerçekte kaldırılmış durumda (404/410). Katalogda olmayan, hata veren (404/410) ve kaldırılma tarihi geçmiş modeller seçicide **hiç gösterilmez** (gerçek hesapta 14/14 çalışan model katalogda, 42/42 kaldırılmış model katalogda yok); kaldırılma tarihi yaklaşanlar uyarıyla görünür. Seçili model çalışmıyorsa listenin başında uyarıyla gösterilir. Hata yüzünden gizlenenler Ayarlar'dan sıfırlanabilir
- Resim eklenmişken seçili model görsel anlamıyorsa, en iyi görsel model önerilir; uygulama hangi modelin resim kabul ettiğini kullandıkça kendisi öğrenir
- Listede olmayan bir modeli kimliğini yazarak doğrudan kullanabilirsiniz

**Hafıza ve süreklilik**
- **Sohbet geçmişi** Room (SQLite) veritabanında saklanır; uygulama açıldığında kaldığınız sohbet açılır
- Kenar çekmecesinde sohbet listesi: arama (başlık + mesaj içeriği), sabitleme, yeniden adlandırma, silme
- **Uzun süreli hafıza:** sohbetlerde kendinizle ilgili paylaştıklarınız (ad, meslek, tercihler, projeler…) arka planda çıkarılır ve *tüm* yeni sohbetlerde modele verilir. "Şunu hatırla: …" ya da "… bilgisini unut" demeniz yeterli. Hafıza ekranında her kaydı görebilir, düzenleyebilir, kapatabilir, silebilirsiniz
- **Sınırsız sohbet uzunluğu:** bağlam bütçesi aşılınca eski mesajlar otomatik özetlenir; özet + son mesajlar modele gönderilir
- Otomatik sohbet başlığı

**Gizlilik**
- API anahtarı cihazda Android Keystore destekli şifreli depoda saklanır
- Veriler yalnızca cihazınızda ve NVIDIA API'sinde bulunur; bulut yedeği kapalıdır

## Kurulum

1. [build.nvidia.com](https://build.nvidia.com/settings/api-keys) adresinden ücretsiz bir API anahtarı (`nvapi-…`) oluşturun.
2. Uygulamayı derleyip yükleyin (aşağıya bakın).
3. **Ayarlar → API anahtarı** alanına yapıştırın ve **Bağlantıyı sına**'ya basın.

## Derleme

Gereksinimler: JDK 17+ ve Android SDK (platform 35).

```bash
echo "sdk.dir=/yol/android-sdk" > local.properties   # Android Studio bunu kendisi oluşturur
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest      # 102 test: API/SSE, bağlam, hafıza, Markdown, ekler, belgeler, yetenekler, seslendirme, yedekleme, veritabanı göçü, uçtan uca (Robolectric)
```

Ya da projeyi doğrudan Android Studio ile açın.

### İmzalı release APK
Telefona kurulabilen sürüm için bir imza anahtarı gerekir. Kök dizine `keystore.properties` koyun (repoya girmez):

```properties
storeFile=kutu-release.jks
storePassword=...
keyAlias=kutu
keyPassword=...
```
Anahtar yoksa `keytool -genkeypair -keystore kutu-release.jks -alias kutu -keyalg RSA -keysize 2048 -validity 10000` ile üretin. Sonra:

```bash
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/app-release.apk (R8 ile küçültülmüş, imzalı)
```
Anahtar yoksa derleme yine çalışır ama APK imzasız çıkar. **Anahtarı ve şifreleri kaybetmeyin:** güncellemeler aynı anahtarla imzalanmak zorundadır.


## Mimari

```
data/db        Room: sohbetler, mesajlar, hafıza kayıtları
data/api       OkHttp + kotlinx.serialization ile NVIDIA istemcisi (SSE akışı dahil)
data/          Ayarlar (şifreli anahtar deposu), model listesi önbelleği
domain/        ChatEngine (üretim, başlık, özet, hafıza çıkarımı), ContextBuilder, MemoryLogic
ui/            Compose ekranları: sohbet, çekmece, hafıza, ayarlar; Markdown oluşturucu
```

`ChatEngine` uygulama kapsamında çalışır: ekranı değiştirseniz ya da sohbetten çıksanız da yanıt üretmeye devam eder.

### Bağlam nasıl kurulur?

Her istekte modele şunlar gider:

1. Sistem istemi (genel ya da sohbete özel) + tarih/saat
2. Etkin hafıza kayıtları
3. Bu sohbetin önceki bölümünün özeti (varsa)
4. Özetlenmemiş son mesajlar (bütçeye sığacak kadarı)

Hafıza çıkarımı, başlık üretimi ve özetleme için **Arka plan modeli** kullanılır (varsayılan: `meta/llama-3.1-8b-instruct`).
Bunlar ek API çağrılarıdır; istemezseniz Ayarlar'dan "Sohbetlerden otomatik öğren"i kapatabilirsiniz.
