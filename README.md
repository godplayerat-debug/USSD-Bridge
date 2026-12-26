# USSD Bridge 📡

**[فارسی](#فارسی) · [English](#english)**

Run USSD codes (balance, data packages, operator menus) on a phone's SIM card from anywhere:
from a laptop browser or from another phone, and get the operator's reply back.

---

## فارسی

### این برنامه چه می‌کند؟
- کد USSD (مثل `*123#`، `*140#`، `*555#`) را از راه دور روی گوشی‌ای که سیم‌کارت دارد اجرا می‌کند.
- **پاسخ اپراتور** را خودکار می‌خواند و برمی‌گرداند؛ در منوهای چندمرحله‌ای می‌توانید پاسخ بدهید یا منو را ببندید.
- اتصال شبیه AnyDesk: هر گوشی یک **شناسه ۹ رقمی** دارد؛ طرف مقابل شناسه را وارد می‌کند و صاحب گوشی **قبول** را می‌زند.
- کنترل از **مرورگر لپ‌تاپ** (داشبورد فارسی)، **برنامه ویندوز** یا **یک گوشی دیگر** با همین اپ.
- سرور سبک و رایگان روی Cloudflare Workers + D1؛ فقط هش کلیدها و کدها ذخیره می‌شود.

### دانلود
از بخش **[Releases](../../releases/latest)**:
- `USSD-Bridge-<نسخه>.apk` برای گوشی (اندروید ۸ به بالا)
- `USSD-Bridge.exe` برای ویندوز (داشبورد را در پنجره خودش باز می‌کند)

### راه‌اندازی گوشی سیم‌کارت‌دار
1. APK را نصب و باز کنید.
2. اجازه **تماس** را بدهید (بدون آن کدی اجرا نمی‌شود).
3. دکمه **دسترسی‌پذیری (Accessibility)** را بزنید و USSD Bridge را روشن کنید؛ برای خواندن پاسخ اپراتور لازم است.
4. دکمه بزرگ **شروع** را بزنید. شناسه ۹ رقمی گوشی نمایش داده می‌شود.
5. در تنظیمات باتری، برنامه را از بهینه‌سازی مستثنا کنید تا سرویس بسته نشود.

### کنترل از لپ‌تاپ یا گوشی دیگر
1. `USSD-Bridge.exe` را اجرا کنید (یا آدرس سرور را در مرورگر باز کنید، یا روی گوشی دوم همین اپ را باز کنید).
2. شناسه ۹ رقمی گوشی را وارد کنید و **اتصال** را بزنید؛ روی گوشی **قبول** را بزنید.
3. کد را بنویسید یا از دکمه‌های آماده بزنید و **اجرا** کنید؛ پاسخ اپراتور همان‌جا می‌آید.
4. قطع دسترسی: «قطع همه لپ‌تاپ‌ها» روی گوشی.

### محدودیت‌ها
- اجرای واقعی روی گوشی و سیم‌کارت شماست؛ گوشی باید روشن و آنلاین باشد.
- روی بعضی گوشی‌ها/نسخه‌های اندروید ممکن است شماره‌گیر تأیید بخواهد.
- فقط کدهای شامل `*`، `#`، رقم و `+` پذیرفته می‌شوند؛ شماره تلفن عادی رد می‌شود.
- نسخه اولیه است؛ مشکل‌ها را در Issues بنویسید.

---

## English

### How it works
```
Laptop / 2nd phone ──POST /send──▶ Cloudflare Worker + D1 ◀──GET /poll── Phone with SIM
                   ◀─GET /results─                        ──POST /ack──▶ (operator reply)
```
- The phone registers once (`/pair/new`) and gets a 9-digit ID. A controller asks by ID (`/pair/request`), the phone owner accepts (`/pair/answer`), and the controller receives its own key (`/pair/wait`).
- The phone polls for jobs, dials the USSD code, and an Accessibility service reads the operator dialog (ignoring its own UI and waiting for a changed menu), then acknowledges with the reply text. Multi-step menus can be answered or closed remotely.
- Auth: per-device keys in the `x-key` header; only SHA-256 hashes of keys and pairing codes are stored; rate limits per IP; jobs expire after one hour.

### Deploy your own server
```bash
npm i -g wrangler
wrangler d1 create ussd-bridge-db     # put the id in wrangler.toml
wrangler deploy
```
Then set `BASE` in `android/app/src/main/java/ir/ussdbridge/Api.kt` and `url` in `windows/main.go` to your Worker URL and rebuild.

### Build
- **Android:** `cd android && gradle assembleDebug` (SDK 34, Gradle 8.7)
- **Windows launcher:** `cd windows && GOOS=windows go build -ldflags "-H windowsgui" -o USSD-Bridge.exe .`

### Layout
```
worker.js      Cloudflare Worker: pairing, queue, results, Persian web dashboard
wrangler.toml  Worker config (D1 binding DB)
android/       Phone app: pairing, poll service, USSD dialing, accessibility reader, remote control UI
windows/       Tiny launcher that opens the dashboard in an app window
```

### License
MIT
