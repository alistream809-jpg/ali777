# MOTION AI

Sohbet tabanlı Android foto/video düzenleme uygulaması. Kullanıcı galeriden medya seçer, ne istediğini yazar; yapay zeka bir düzenleme planı üretir ve cihazdaki Media3 motoru gerçek MP4/JPEG çıktısı üretir.

```
app/        Android (Kotlin, Jetpack Compose, Firebase Auth + Firestore, Media3 Transformer)
backend/    Cloudflare Worker: API anahtarlarını saklar, Firebase token doğrular, günlük kredi uygular
.github/    build-apk.yml (APK üretir), deploy-backend.yml (Worker'ı yayınlar)
firestore.rules
```

## Mimari
- Medya cihazda kalır. Yapay zekaya sadece birkaç küçük JPEG kare (video için örneklenmiş) gönderilir. Hiçbir sağlayıcı videoyu doğrudan görmez/düzenlemez; bu bilinçli ve ekranda belirtilir.
- AI yalnızca JSON plan üretir (kırpma, en-boy oranı, hız, parlaklık/kontrast/doygunluk/sıcaklık, zoom, metin/altyazı, ses). Plan `VideoEditor` (Media3) ile gerçekten render edilir. Çıktı dosyası okunup gerçek süre/çözünürlük/boyut doğrulanmadan "başarılı" denmez.
- Foto için: yerel ayarlar (`ImageEditor`) + gerekirse backend üzerinden gerçek görüntü modeli (Gemini görüntü / Cloudflare img2img).
- Sağlayıcılar: Gemini, Groq, Hugging Face, OpenRouter, Cloudflare Workers AI + AUTO (yedekli geçiş).
- Krediler: kullanıcı başına günlük (varsayılan 40). Bu uygulamanın kendi limitidir; sağlayıcıların kota limitleri ayrıdır.

## Desteklenmeyenler (dürüst liste)
Klipler arası geçiş, stabilizasyon, nesne silme, video arka plan değiştirme, yeni video üretimi, müzik üretimi ve müziğin gerçek ritim tespiti YOK. "Beat sync" yalnızca AI'nin seçtiği BPM'e göre ritmik zoom'dur.

## KURULUM (sırayla)

### 1) Firebase
1. console.firebase.google.com > yeni proje.
2. Authentication > Sign-in method: **Google** ve **Email/Password** aç.
3. Firestore Database oluştur, `firestore.rules` içeriğini Rules'a yapıştır.
4. Project settings > Add app > Android, paket adı: `com.motionai.app`, **SHA-1**: GitHub Actions logundaki "Show signing SHA-1" adımında yazan değer (repo'daki `app/debug.keystore` sabit olduğu için hiç değişmez). İlk SHA-1: `49:AE:21:79:62:F4:10:5C:0A:78:75:F8:E3:0F:69:99:55:6A:6E:FA`
5. `google-services.json` dosyasını indir (SHA-1 ekledikten SONRA indir, Google girişi için gerekli).

### 2) Backend (Cloudflare, ücretsiz)
```
cd backend
npm install
npx wrangler login
npx wrangler kv namespace create USAGE        # çıkan id'yi wrangler.toml'a yaz
# wrangler.toml içinde FIREBASE_PROJECT_ID değerini yaz
npx wrangler secret put GEMINI_API_KEY        # aistudio.google.com
npx wrangler secret put GROQ_API_KEY          # console.groq.com
npx wrangler secret put HF_API_KEY            # huggingface.co/settings/tokens
npx wrangler secret put OPENROUTER_API_KEY    # openrouter.ai/keys
npx wrangler deploy                           # çıktıdaki https://....workers.dev adresi = BACKEND_URL
```
Cloudflare Workers AI için anahtar gerekmez (binding). Anahtarı olmayan sağlayıcı uygulamada "Not configured" görünür. Model adları sık değişir: `wrangler.toml` içindeki `*_MODEL` değerlerini güncelleyin; uygulamadaki model panelinde yenile düğmesi gerçek bağlantı testi yapar.

### 3) GitHub'da APK
1. Bu klasörün tamamını bir GitHub deposuna yükle (main dalı).
2. Settings > Secrets and variables > Actions > New repository secret:
   - `GOOGLE_SERVICES_JSON` : google-services.json içeriği (düz JSON ya da base64)
   - `BACKEND_URL` : Worker adresi
3. Actions > **Build APK** > Run workflow. Bitince "MOTION-AI-apk" artifact'ından APK'yı indir.

(Opsiyonel) `Deploy backend` workflow'u için `CLOUDFLARE_API_TOKEN` ve `CLOUDFLARE_ACCOUNT_ID` secret'ları.

## Test durumu
- Backend: `cd backend && node test/backend.test.mjs` (gerçek RSA imzalı token, kota, yedekli geçiş, durum testi; ağ sahte). Geçiyor.
- Android: bu ortamda Android SDK olmadığı için derlenmedi ve cihazda denenmedi. İlk Actions çalıştırmasında derleme hatası çıkarsa log'u paylaşın.
