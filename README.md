# Tawid Chicken + Mines — School demo project

Limang hiwalay na Android app sa iisang project. Isang build sa GitHub ang gagawa ng limang APK.

| App | Module | Ano ito |
| --- | --- | --- |
| Tawid Chicken Demo | `tawidchicken` | Play-money na road-crossing game. |
| Auto Clicker Sensor | `autoclicker` | Overlay: SENSOR + TAP na pumipindot kapag dumaan ang kotse. |
| Minahan Demo | `minahan` | Play-money na Mines (5×5). May **"Presentation leak"** toggle. |
| Mines Lab | `mineslab` | X-ray ng sariling board + "Hanapin ang pattern" na eksperimento. |
| Mines X-ray | `minesxray` | Overlay na BUMABASA ng leak ng Minahan Demo at ipinapakita ang bomba. |

## Ang aral (client-side vs server-side) — ito ang thesis ng presentation
- **Minahan Demo + Mines X-ray** = tandem. Kapag ON ang "Presentation leak" sa demo, inilalabas ng laro ang lokasyon ng bomba sa isang maliit na guhit ng kulay sa itaas (isang SADYANG **client-side leak** — pagkakamali ng developer). Binabasa ito ng Mines X-ray overlay sa pamamagitan ng screen capture at ipinapakita kung nasaan ang bomba.
- **Bakit ito gumagana:** dahil ang sagot (bomba) ay nasa phone/screen (client-side).
- **Bakit HINDI ito gagana sa totoong laro:** sa JILI at iba pang tunay na Mines, nasa **server** ang bomba at hindi ipinapadala sa phone hangga't hindi tapos ang round. Walang leak, kaya walang makikita ang overlay. Walang predictor o overlay na makakakita ng tunay na bomba o makakatalo sa house edge.
- Patayin ang "Presentation leak" para ipakita: biglang **"Walang leak — server-side"** na ang overlay. Iyan ang perpektong demonstrasyon.

## Gumawa ng APK online (walang Android Studio)
1. I-upload ang LAHAT ng laman ng folder na ito sa GitHub repo (kasama ang `.github`).
2. Buksan ang Actions → "Build APKs" (~4–7 min).
3. I-download ang `mga-apk` (zip) — limang APK ang nasa loob.

## Demo tandem (Minahan + X-ray)
1. Mines X-ray: payagan ang overlay → Simulan ang scanner → piliin ang BUONG SCREEN.
2. Buksan ang Minahan Demo → i-ON ang "Presentation leak" → START.
3. Lalabas sa overlay ang 5×5 map ng bomba. I-OFF ang leak → "Walang leak — server-side".
