# Tawid Chicken + Auto Clicker Sensor (school project)

Dalawang hiwalay na Android app sa iisang project:

| App | Ano ito |
| --- | --- |
| **Tawid Chicken Demo** (`tawidchicken`) | Ang play-money na laro (walang totoong pera). |
| **Auto Clicker Sensor** (`autoclicker`) | Lumulutang na SENSOR at TAP sa ibabaw ng ibang app. Kapag may dumaan sa sensor at lumampas na, pipindutin ng TAP ang puwesto nito. |

## Paano gumawa ng APK online (walang Android Studio)
1. Gumawa ng libreng account sa github.com.
2. Gumawa ng bagong repository (puwedeng Private).
3. Sa repository: **Add file → Upload files**. I-drag ang LAHAT ng laman ng folder na ito, kasama ang `.github` folder. Pindutin ang **Commit changes**.
   - Tip: kung hindi lumalabas ang `.github` folder sa file picker, gumawa ng file sa GitHub na may pangalang `.github/workflows/build.yml` at i-paste ang laman nito.
4. Buksan ang tab na **Actions**. Kusang tatakbo ang "Build APKs" (mga 3–6 minuto). Kung hindi, piliin ito at pindutin ang **Run workflow**.
5. Kapag berde na ang check, buksan ang run at i-download ang **mga-apk** sa ibaba (zip). Nasa loob ang dalawang APK.
6. Ilipat sa phone, buksan, at payagan ang "Install unknown apps".

## Paggamit ng Auto Clicker Sensor
1. Buksan ang Auto Clicker Sensor → **1. Payagan ang overlay**.
2. **2. Buksan ang Accessibility settings** → Installed apps → Auto Clicker Sensor → ON.
3. **3. Simulan ang sensor overlay** → piliin ang **buong screen** (hindi isang app lang) kapag tinanong.
4. Buksan ang Tawid Chicken Demo.
5. I-drag ang dilaw na kahon (SENSOR) sa lane sa harap ng manok, at ang berdeng bilog (TAP) sa ibabaw ng GO button.
6. Pindutin ang **LOCK** habang WALANG kotse sa sensor (dito niya kinukuha ang kulay ng bakanteng kalsada).
7. Kapag may kotse sa sensor, nagiging pula ito. Paglampas ng kotse, pipindot ang TAP pagkatapos ng delay (0/50/100/250 ms, pindutin para palitan).
8. **EDIT** para ilipat ulit, **✕** para ihinto.

## Para sa presentation: bakit hindi nito napapataas ang panalo
Sa Tawid Chicken (at sa mga totoong ganitong laro), napagpapasyahan ang resulta ng random number generator sa mismong sandali ng pindot. Palabas lang ang mga kotse. Kaya kahit gaano kabilis o katiyak ang sensor, pareho pa rin ang tsansang mabangga. Magandang demo ito ng: screen capture + pixel detection, accessibility gestures, at RNG.
