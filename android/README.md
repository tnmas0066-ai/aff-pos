# แอป Android ของร้าน (Bar Raks POS)

แอปนี้เปิดโปรแกรม POS (หน้าเว็บ https://tnmas0066-ai.github.io/aff-pos/) ในตัวแอป และเพิ่ม `window.SunmiBridge`
ให้หน้าเว็บพิมพ์เข้า **เครื่องพิมพ์ในตัวของเครื่อง Sunmi** ได้ตรง (ใช้ Sunmi printerlibrary) ซึ่งหน้าเว็บใน Chrome ทำไม่ได้

| ฟังก์ชัน | ค่าที่คืน |
|---|---|
| `SunmiBridge.status()` | `ready` / `binding` / `none` |
| `SunmiBridge.print(base64)` | `ok` หรือ `err:ข้อความ` (ข้อมูลเป็น ESC/POS) |
| `SunmiBridge.saveFile(name, base64, mime)` | `ok:Download/ชื่อไฟล์` หรือ `err:…` |

## สร้างแอป
GitHub Actions (`.github/workflows/android.yml`) สร้างให้อัตโนมัติเมื่อแก้ไฟล์ในโฟลเดอร์นี้ แล้วแนบ `BarRaksPOS.apk` ไว้ที่ Releases → `android-latest`

ต้องตั้ง Repository secrets 2 ตัว เพื่อให้แอปทุกเวอร์ชันเซ็นด้วยกุญแจเดียวกัน (ติดตั้งทับได้ ข้อมูลไม่หาย):
- `POS_KEYSTORE_B64` — ไฟล์ .jks แปลงเป็น base64
- `POS_KEY_PASS` — รหัสผ่านของไฟล์ .jks (alias `pos`)

สร้างเองในเครื่อง: `gradle -p android assembleRelease` (ต้องมี Android SDK และ JDK 17)
